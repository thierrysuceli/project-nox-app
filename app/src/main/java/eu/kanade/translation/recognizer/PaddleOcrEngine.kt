package eu.kanade.translation.recognizer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.Build
import com.paddle.ocr.PaddleOCR
import com.paddle.ocr.model.OCRRunResult
import com.paddle.ocr.util.OpenCVUtils
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat

class PaddleOcrEngine(
    context: Context,
    override val language: TextRecognizerLanguage,
    private val detLimitSideLen: Int = 960,
) : OcrEngine {
    override val type = OcrEngineType.PADDLE_OCR

    private val appContext = context.applicationContext
    private val mutex = Mutex()
    private var paddleOcr: PaddleOCR? = null

    init {
        require(type.supports(language)) { "PaddleOCR does not support $language" }
    }

    override suspend fun recognize(image: OcrImage): OcrPage = mutex.withLock {
        val pageStart = System.nanoTime()
        var initializationTimeMs = 0L
        try {
            val engine = paddleOcr ?: run {
                val initializationStart = System.nanoTime()
                PaddleOcrRuntime.requireOpenCv { OpenCVUtils.init(appContext) }
                val langDir = java.io.File(appContext.filesDir, "models/paddle/${language.name.lowercase()}")
                val customRecModel = java.io.File(langDir, "inference.onnx")
                val customRecConfig = java.io.File(langDir, "inference.yml").takeIf { it.exists() }
                    ?: java.io.File(langDir, "dict.txt")
                val ocrConfig = com.paddle.ocr.PaddleOCRConfig(detLimitSideLen = detLimitSideLen)
                val instance = if (customRecModel.exists() && customRecConfig.exists()) {
                    PaddleOCR.create(
                        appContext,
                        ocrConfig,
                        com.paddle.ocr.EngineConfig(),
                        detModelAssetPath = "models/det/inference.onnx",
                        recModelAssetPath = customRecModel.absolutePath,
                        recConfigAssetPath = customRecConfig.absolutePath,
                    )
                } else {
                    PaddleOCR.create(appContext, ocrConfig)
                }
                instance.also {
                    paddleOcr = it
                    initializationTimeMs = elapsedMs(initializationStart)
                }
            }

            val boundsOptions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            image.openInputStream().use { BitmapFactory.decodeStream(it, null, boundsOptions) }
            val probedW = boundsOptions.outWidth
            val probedH = boundsOptions.outHeight
            // Fork: long strips are cut at blank rows when possible (measured only when the strip needs tiles)
            val tiles = PaddleWebtoonTiler.planTiles(probedW, probedH).let { fixed ->
                if (fixed.size <= 1) {
                    fixed
                } else {
                    PaddleWebtoonTiler.planTiles(
                        probedW,
                        probedH,
                        blankRows = BlankRowSampler.measure(image.openInputStream, probedW, probedH),
                    )
                }
            }

            if (tiles.size <= 1) {
                val bitmap = image.openInputStream().use { BitmapFactory.decodeStream(it) }
                    ?: throw IllegalStateException("Unable to decode image for OCR")
                val result = try {
                    engine.recognize(bitmap)
                } finally {
                    bitmap.recycle()
                }
                require(result.imageWidth > 0 && result.imageHeight > 0) { "Unable to decode OCR image dimensions" }
                val blocks = result.results.mapNotNull { block ->
                    PaddleTextBlockMapper.map(
                        text = block.text,
                        confidence = block.confidence,
                        points = block.box.points.map { point -> OcrPoint(point.x, point.y) },
                        pageWidth = result.imageWidth,
                        sourceLanguage = language,
                    )
                }
                val totalTimeMs = elapsedMs(pageStart)
                logcat(LogPriority.INFO) {
                    "OCR page engine=PADDLE_OCR tiles=1 initMs=$initializationTimeMs ocrMs=${result.totalTimeMs} " +
                        "totalMs=$totalTimeMs blocks=${blocks.size} detMs=${result.detectionTimeMs} " +
                        "recMs=${result.recognitionTimeMs} detShape=${result.detInputShape.joinToString("x")}"
                }
                return@withLock OcrPage(
                    width = result.imageWidth,
                    height = result.imageHeight,
                    blocks = blocks,
                    metrics = OcrPerformanceMetrics(
                        initializationTimeMs = initializationTimeMs,
                        ocrTimeMs = result.totalTimeMs,
                        totalTimeMs = totalTimeMs,
                        detectionTimeMs = result.detectionTimeMs,
                        recognitionTimeMs = result.recognitionTimeMs,
                    ),
                )
            }

            val tiled = recognizeTiledWebtoon(image, engine, probedW, probedH, tiles)
            val totalTimeMs = elapsedMs(pageStart)
            logcat(LogPriority.INFO) {
                "OCR page engine=PADDLE_OCR tiles=${tiles.size} initMs=$initializationTimeMs ocrMs=${tiled.ocrMs} " +
                    "totalMs=$totalTimeMs blocks=${tiled.blocks.size} detMs=${tiled.detMs} " +
                    "recMs=${tiled.recMs} detShape=${tiled.detShape}"
            }
            OcrPage(
                width = probedW,
                height = probedH,
                blocks = tiled.blocks,
                metrics = OcrPerformanceMetrics(
                    initializationTimeMs = initializationTimeMs,
                    ocrTimeMs = tiled.ocrMs,
                    totalTimeMs = totalTimeMs,
                    detectionTimeMs = tiled.detMs,
                    recognitionTimeMs = tiled.recMs,
                ),
            )
        } catch (error: Throwable) {
            logcat(LogPriority.ERROR, error) {
                "OCR failure engine=PADDLE_OCR totalMs=${elapsedMs(pageStart)} error=${error::class.simpleName}"
            }
            throw error
        }
    }

    private data class TiledOcrSummary(
        val blocks: List<OcrTextBlock>,
        val ocrMs: Long,
        val detMs: Long,
        val recMs: Long,
        val detShape: String,
    )

    private suspend fun recognizeTiledWebtoon(
        image: OcrImage,
        engine: PaddleOCR,
        pageWidth: Int,
        pageHeight: Int,
        tiles: List<PaddleWebtoonTiler.TileWindow>,
    ): TiledOcrSummary {
        val rawBlocks = ArrayList<OcrTextBlock>()
        var ocrMs = 0L
        var detMs = 0L
        var recMs = 0L
        var lastShape = ""
        val decodeOpts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }

        val usedRegionDecoder = image.openInputStream().use { stream ->
            val decoder = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    BitmapRegionDecoder.newInstance(stream)
                } else {
                    @Suppress("DEPRECATION")
                    BitmapRegionDecoder.newInstance(stream, false)
                }
            }.getOrNull() ?: return@use false

            try {
                for ((index, tile) in tiles.withIndex()) {
                    val rect = Rect(0, tile.top, pageWidth, tile.bottom)
                    val tileBitmap = decoder.decodeRegion(rect, decodeOpts) ?: continue
                    val tileRes: OCRRunResult = try {
                        engine.recognize(tileBitmap)
                    } finally {
                        tileBitmap.recycle()
                    }
                    ocrMs += tileRes.totalTimeMs
                    detMs += tileRes.detectionTimeMs
                    recMs += tileRes.recognitionTimeMs
                    if (lastShape.isEmpty() && tileRes.detInputShape.isNotEmpty()) {
                        lastShape = tileRes.detInputShape.joinToString("x")
                    }
                    collectTileBlocks(
                        tileRes = tileRes,
                        tile = tile,
                        prevTile = tiles.getOrNull(index - 1),
                        nextTile = tiles.getOrNull(index + 1),
                        pageWidth = pageWidth,
                        out = rawBlocks,
                    )
                }
                true
            } finally {
                decoder.recycle()
            }
        }

        if (!usedRegionDecoder) {
            var sampleSize = 1
            while ((pageWidth / sampleSize).toLong() * (pageHeight / sampleSize).toLong() > 16_000_000L &&
                pageWidth / (sampleSize * 2) >= 480
            ) {
                sampleSize *= 2
            }
            val fallbackOpts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inSampleSize = sampleSize
            }
            val fullBitmap = image.openInputStream().use { BitmapFactory.decodeStream(it, null, fallbackOpts) }
                ?: throw IllegalStateException("Unable to decode image for OCR")
            try {
                val scaleX = pageWidth.toFloat() / fullBitmap.width.coerceAtLeast(1)
                val scaleY = pageHeight.toFloat() / fullBitmap.height.coerceAtLeast(1)
                for ((index, tile) in tiles.withIndex()) {
                    val sampledTop = (tile.top / scaleY).toInt().coerceIn(0, fullBitmap.height - 1)
                    val sampledBottom = (tile.bottom / scaleY).toInt().coerceIn(sampledTop + 1, fullBitmap.height)
                    val sliceHeight = sampledBottom - sampledTop
                    if (sliceHeight <= 0) continue
                    val tileBitmap = Bitmap.createBitmap(fullBitmap, 0, sampledTop, fullBitmap.width, sliceHeight)
                    val tileRes: OCRRunResult = try {
                        engine.recognize(tileBitmap)
                    } finally {
                        if (tileBitmap !== fullBitmap) tileBitmap.recycle()
                    }
                    ocrMs += tileRes.totalTimeMs
                    detMs += tileRes.detectionTimeMs
                    recMs += tileRes.recognitionTimeMs
                    if (lastShape.isEmpty() && tileRes.detInputShape.isNotEmpty()) {
                        lastShape = tileRes.detInputShape.joinToString("x")
                    }
                    val scaledTileRes = if (sampleSize == 1) {
                        tileRes
                    } else {
                        tileRes.copy(
                            results = tileRes.results.map { item ->
                                item.copy(
                                    box = item.box.copy(
                                        points = item.box.points.map { pt ->
                                            android.graphics.PointF(pt.x * scaleX, pt.y * scaleY)
                                        },
                                    ),
                                )
                            },
                        )
                    }
                    val adjustedTile = if (sampleSize == 1) {
                        tile
                    } else {
                        val actualTop = (sampledTop * scaleY).toInt()
                        val actualBottom = (sampledBottom * scaleY).toInt().coerceAtLeast(actualTop + 1)
                        PaddleWebtoonTiler.TileWindow(top = actualTop, bottom = actualBottom)
                    }
                    collectTileBlocks(
                        tileRes = scaledTileRes,
                        tile = adjustedTile,
                        prevTile = tiles.getOrNull(index - 1),
                        nextTile = tiles.getOrNull(index + 1),
                        pageWidth = pageWidth,
                        out = rawBlocks,
                    )
                }
            } finally {
                fullBitmap.recycle()
            }
        }

        return TiledOcrSummary(
            blocks = PaddleWebtoonTiler.deduplicateBlocks(rawBlocks),
            ocrMs = ocrMs,
            detMs = detMs,
            recMs = recMs,
            detShape = lastShape,
        )
    }

    private fun collectTileBlocks(
        tileRes: OCRRunResult,
        tile: PaddleWebtoonTiler.TileWindow,
        prevTile: PaddleWebtoonTiler.TileWindow?,
        nextTile: PaddleWebtoonTiler.TileWindow?,
        pageWidth: Int,
        out: MutableList<OcrTextBlock>,
    ) {
        for (item in tileRes.results) {
            val localPoints = item.box.points.map { point -> OcrPoint(point.x, point.y) }
            if (PaddleWebtoonTiler.isClippedAtTileSeam(localPoints, tile, prevTile, nextTile)) {
                continue
            }
            val pagePoints = localPoints.map { point -> OcrPoint(point.x, point.y + tile.top) }
            val mapped = PaddleTextBlockMapper.map(
                text = item.text,
                confidence = item.confidence,
                points = pagePoints,
                pageWidth = pageWidth,
                sourceLanguage = language,
            )
            if (mapped != null) {
                out += mapped
            }
        }
    }

    override suspend fun release() {
        mutex.withLock {
            try {
                paddleOcr?.release()
            } finally {
                paddleOcr = null
            }
        }
    }

    private fun elapsedMs(startNanos: Long): Long = (System.nanoTime() - startNanos) / NANOS_PER_MILLISECOND

    private companion object {
        const val NANOS_PER_MILLISECOND = 1_000_000L
    }
}

internal object PaddleOcrRuntime {
    fun requireOpenCv(initializer: () -> Boolean) {
        check(initializer()) { "Unable to initialize OpenCV for PaddleOCR" }
    }
}
