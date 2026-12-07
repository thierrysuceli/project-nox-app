package eu.kanade.translation.recognizer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.Build
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat

class MlKitOcrEngine(
    context: Context,
    override val language: TextRecognizerLanguage,
) : OcrEngine {
    override val type = OcrEngineType.ML_KIT

    private val appContext = context.applicationContext
    private val initializationStart = System.nanoTime()
    private val recognizer = TextRecognition.getClient(
        when (language) {
            TextRecognizerLanguage.ENGLISH -> TextRecognizerOptions.DEFAULT_OPTIONS
            TextRecognizerLanguage.CHINESE -> ChineseTextRecognizerOptions.Builder().build()
            TextRecognizerLanguage.JAPANESE -> JapaneseTextRecognizerOptions.Builder().build()
            TextRecognizerLanguage.KOREAN -> KoreanTextRecognizerOptions.Builder().build()
        },
    )
    private val initializationTimeMs = elapsedMs(initializationStart)
    private var initializationReported = false

    override suspend fun recognize(image: OcrImage): OcrPage = withContext(Dispatchers.IO) {
        val pageStart = System.nanoTime()
        try {
            val boundsOptions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            runCatching {
                image.openInputStream().use { BitmapFactory.decodeStream(it, null, boundsOptions) }
            }
            val probedW = boundsOptions.outWidth
            val probedH = boundsOptions.outHeight
            val tiles = if (probedW > 0 && probedH > 0) {
                val fixed = PaddleWebtoonTiler.planTiles(
                    imageWidth = probedW,
                    imageHeight = probedH,
                    detLimitSideLen = MLKIT_TILE_MAX_SIDE,
                    targetMinDetWidth = MLKIT_MIN_TILE_WIDTH,
                )
                // Fork: long strips are cut at blank rows when possible
                if (fixed.size <= 1) {
                    fixed
                } else {
                    PaddleWebtoonTiler.planTiles(
                        imageWidth = probedW,
                        imageHeight = probedH,
                        detLimitSideLen = MLKIT_TILE_MAX_SIDE,
                        targetMinDetWidth = MLKIT_MIN_TILE_WIDTH,
                        blankRows = BlankRowSampler.measure(image.openInputStream, probedW, probedH),
                    )
                }
            } else {
                emptyList()
            }

            if (tiles.size > 1) {
                val tiledResult = recognizeTiledWebtoon(image, probedW, probedH, tiles, pageStart)
                if (tiledResult != null) {
                    return@withContext tiledResult
                }
            }

            val inputImage = InputImage.fromFilePath(appContext, image.uri)
            val ocrStart = System.nanoTime()
            val result = recognizer.process(inputImage).await()
            val ocrTimeMs = elapsedMs(ocrStart)
            val blocks = extractBlocks(result, offsetY = 0f)
            val reportedInitializationMs = consumeInitializationTimeMs()
            val totalTimeMs = elapsedMs(pageStart)
            logcat(LogPriority.INFO) {
                "OCR page engine=ML_KIT tiles=1 initMs=$reportedInitializationMs ocrMs=$ocrTimeMs " +
                    "totalMs=$totalTimeMs blocks=${blocks.size}"
            }
            OcrPage(
                width = inputImage.width,
                height = inputImage.height,
                blocks = blocks,
                metrics = OcrPerformanceMetrics(
                    initializationTimeMs = reportedInitializationMs,
                    ocrTimeMs = ocrTimeMs,
                    totalTimeMs = totalTimeMs,
                ),
            )
        } catch (error: Throwable) {
            logcat(LogPriority.ERROR, error) {
                "OCR failure engine=ML_KIT totalMs=${elapsedMs(pageStart)} error=${error::class.simpleName}"
            }
            throw error
        }
    }

    private suspend fun recognizeTiledWebtoon(
        image: OcrImage,
        pageWidth: Int,
        pageHeight: Int,
        tiles: List<PaddleWebtoonTiler.TileWindow>,
        pageStart: Long,
    ): OcrPage? {
        val rawBlocks = ArrayList<OcrTextBlock>()
        var ocrTimeMs = 0L
        val decodeOpts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }

        var decodedAny = image.openInputStream().use { stream ->
            val decoder = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    BitmapRegionDecoder.newInstance(stream)
                } else {
                    @Suppress("DEPRECATION")
                    BitmapRegionDecoder.newInstance(stream, false)
                }
            }.getOrNull() ?: return@use false

            try {
                val decoderWidth = decoder.width
                val decoderHeight = decoder.height
                if (decoderWidth <= 0 || decoderHeight <= 0) return@use false
                for ((index, tile) in tiles.withIndex()) {
                    val safeTop = tile.top.coerceIn(0, decoderHeight - 1)
                    val safeBottom = tile.bottom.coerceIn(safeTop + 1, decoderHeight)
                    val safeRight = pageWidth.coerceIn(1, decoderWidth)
                    val tileBitmap = runCatching {
                        decoder.decodeRegion(Rect(0, safeTop, safeRight, safeBottom), decodeOpts)
                    }.getOrNull() ?: continue
                    val prevTile = tiles.getOrNull(index - 1)
                    val nextTile = tiles.getOrNull(index + 1)
                    val tileResult = try {
                        val sliceStart = System.nanoTime()
                        val inputImage = InputImage.fromBitmap(tileBitmap, 0)
                        val result = recognizer.process(inputImage).await()
                        ocrTimeMs += elapsedMs(sliceStart)
                        result
                    } finally {
                        tileBitmap.recycle()
                    }
                    extractBlocks(tileResult, offsetY = 0f).forEach { localBlock ->
                        val corners = listOf(
                            OcrPoint(localBlock.x, localBlock.y),
                            OcrPoint(localBlock.x + localBlock.width, localBlock.y),
                            OcrPoint(localBlock.x + localBlock.width, localBlock.y + localBlock.height),
                            OcrPoint(localBlock.x, localBlock.y + localBlock.height),
                        )
                        if (!PaddleWebtoonTiler.isClippedAtTileSeam(corners, tile, prevTile, nextTile)) {
                            rawBlocks += localBlock.copy(y = localBlock.y + tile.top)
                        }
                    }
                }
                true
            } finally {
                decoder.recycle()
            }
        }
        if (!decodedAny) {
            var sampleSize = 1
            while ((pageWidth / sampleSize).toLong() * (pageHeight / sampleSize).toLong() > 16_000_000L &&
                pageWidth / (sampleSize * 2) >= MLKIT_MIN_TILE_WIDTH
            ) {
                sampleSize *= 2
            }
            val fallbackOpts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inSampleSize = sampleSize
            }
            val fullBitmap = runCatching {
                image.openInputStream().use { BitmapFactory.decodeStream(it, null, fallbackOpts) }
            }.getOrNull()
            if (fullBitmap != null) {
                try {
                    val scaleX = pageWidth.toFloat() / fullBitmap.width.coerceAtLeast(1)
                    val scaleY = pageHeight.toFloat() / fullBitmap.height.coerceAtLeast(1)
                    for ((index, tile) in tiles.withIndex()) {
                        val sampledTop = (tile.top / scaleY).toInt().coerceIn(0, fullBitmap.height - 1)
                        val sampledBottom = (tile.bottom / scaleY).toInt().coerceIn(sampledTop + 1, fullBitmap.height)
                        val sliceHeight = sampledBottom - sampledTop
                        if (sliceHeight <= 0) continue
                        val tileBitmap = Bitmap.createBitmap(fullBitmap, 0, sampledTop, fullBitmap.width, sliceHeight)
                        val prevTile = tiles.getOrNull(index - 1)
                        val nextTile = tiles.getOrNull(index + 1)
                        val tileResult = try {
                            val sliceStart = System.nanoTime()
                            val inputImage = InputImage.fromBitmap(tileBitmap, 0)
                            val result = recognizer.process(inputImage).await()
                            ocrTimeMs += elapsedMs(sliceStart)
                            result
                        } finally {
                            if (tileBitmap !== fullBitmap) tileBitmap.recycle()
                        }
                        extractBlocks(tileResult, offsetY = 0f).forEach { sampledBlock ->
                            val localBlock = sampledBlock.copy(
                                x = sampledBlock.x * scaleX,
                                y = sampledBlock.y * scaleY,
                                width = sampledBlock.width * scaleX,
                                height = sampledBlock.height * scaleY,
                                symbolWidth = sampledBlock.symbolWidth * scaleX,
                                symbolHeight = sampledBlock.symbolHeight * scaleY,
                            )
                            val actualTop = sampledTop * scaleY
                            val corners = listOf(
                                OcrPoint(localBlock.x, localBlock.y),
                                OcrPoint(localBlock.x + localBlock.width, localBlock.y),
                                OcrPoint(localBlock.x + localBlock.width, localBlock.y + localBlock.height),
                                OcrPoint(localBlock.x, localBlock.y + localBlock.height),
                            )
                            if (!PaddleWebtoonTiler.isClippedAtTileSeam(corners, tile, prevTile, nextTile)) {
                                rawBlocks += localBlock.copy(y = localBlock.y + actualTop)
                            }
                        }
                    }
                    decodedAny = true
                } finally {
                    fullBitmap.recycle()
                }
            }
        }
        if (!decodedAny) return null

        val deduplicated = PaddleWebtoonTiler.deduplicateBlocks(rawBlocks)
        val reportedInitializationMs = consumeInitializationTimeMs()
        val totalTimeMs = elapsedMs(pageStart)
        logcat(LogPriority.INFO) {
            "OCR page engine=ML_KIT tiles=${tiles.size} initMs=$reportedInitializationMs ocrMs=$ocrTimeMs " +
                "totalMs=$totalTimeMs blocks=${deduplicated.size}"
        }
        return OcrPage(
            width = pageWidth,
            height = pageHeight,
            blocks = deduplicated,
            metrics = OcrPerformanceMetrics(
                initializationTimeMs = reportedInitializationMs,
                ocrTimeMs = ocrTimeMs,
                totalTimeMs = totalTimeMs,
            ),
        )
    }

    private fun extractBlocks(result: Text, offsetY: Float): List<OcrTextBlock> {
        return result.textBlocks.flatMap { block ->
            val bounds = block.boundingBox ?: return@flatMap emptyList()
            val lineInputs = block.lines.mapNotNull { line ->
                val lineBounds = line.boundingBox ?: return@mapNotNull null
                val symbols = line.elements
                    .flatMap { it.symbols }
                    .mapNotNull { it.boundingBox }
                    .filter { it.width() > 0 && it.height() > 0 }
                MlKitLineInput(
                    text = line.text,
                    x = lineBounds.left.toFloat(),
                    y = lineBounds.top.toFloat(),
                    width = lineBounds.width().toFloat(),
                    height = lineBounds.height().toFloat(),
                    symbolWidths = symbols.map { it.width().toFloat() },
                    symbolHeights = symbols.map { it.height().toFloat() },
                    angle = line.angle,
                )
            }
            val clustered = MlKitLineClusterer.clusterLines(lineInputs, offsetY)
            if (clustered.isNotEmpty()) return@flatMap clustered

            val symbolBounds = block.lines
                .flatMap { it.elements }
                .flatMap { it.symbols }
                .mapNotNull { it.boundingBox }
                .filter { it.width() > 0 && it.height() > 0 }
            val medianSymbolWidth = if (symbolBounds.isNotEmpty()) {
                val widths = symbolBounds.map { it.width() }.sorted()
                widths[widths.size / 2].toFloat()
            } else {
                1f
            }
            val medianSymbolHeight = if (symbolBounds.isNotEmpty()) {
                val heights = symbolBounds.map { it.height() }.sorted()
                heights[heights.size / 2].toFloat()
            } else {
                1f
            }

            listOf(
                OcrTextBlock(
                    text = block.text,
                    x = bounds.left.toFloat(),
                    y = bounds.top.toFloat() + offsetY,
                    width = bounds.width().toFloat(),
                    height = bounds.height().toFloat(),
                    symbolWidth = medianSymbolWidth,
                    symbolHeight = medianSymbolHeight,
                    angle = block.lines.firstOrNull()?.angle ?: 0f,
                ),
            )
        }
    }

    private fun consumeInitializationTimeMs(): Long {
        val reported = if (initializationReported) 0L else initializationTimeMs
        initializationReported = true
        return reported
    }

    override suspend fun release() {
        recognizer.close()
    }

    private fun elapsedMs(startNanos: Long): Long = (System.nanoTime() - startNanos) / NANOS_PER_MILLISECOND

    private companion object {
        const val NANOS_PER_MILLISECOND = 1_000_000L
        const val MLKIT_TILE_MAX_SIDE = 4096
        const val MLKIT_MIN_TILE_WIDTH = 1024
    }
}
