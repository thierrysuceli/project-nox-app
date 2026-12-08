package eu.kanade.translation.presentation

import android.util.Log
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.model.TranslationRegion
import eu.kanade.translation.model.fontSourceSymHeight
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

/**
 * EXPERIMENTAL (cronos-exp): debug-only dump of where translated text lands, one logcat line per block
 * (tag [CronosFitLog.TAG], single-line JSON), emitted only when a block's final layout changes.
 * Read-only: nothing here feeds back into layout.
 */
data class CronosFitPageInfo(
    val chapterId: Long?,
    val chapterName: String?,
    val pageIndex: Int?,
    val viewer: String,
) {
    companion object {
        /** Null in release builds, so callers pay nothing there. */
        fun fromOrNull(page: ReaderPage?, viewer: String): CronosFitPageInfo? {
            if (!CronosFitLog.enabled || page == null) return null
            val chapter = runCatching { page.chapter.chapter }.getOrNull()
            return CronosFitPageInfo(
                chapterId = chapter?.id,
                chapterName = runCatching { chapter?.name }.getOrNull(),
                pageIndex = page.index,
                viewer = viewer,
            )
        }
    }
}

/** Per-block memory of the last logged layout key (plain field, never triggers recomposition). */
class CronosFitLogMemo {
    @JvmField var lastKey: String? = null
}

internal object CronosFitLog {
    const val TAG = "CronosFit"

    @JvmField val enabled: Boolean = BuildConfig.DEBUG

    private val seq = AtomicLong(0)
    private const val MAX_LINE_BYTES = 3500
    private const val CHUNK_CHARS = 1200

    /** A value already serialized as JSON. */
    class Raw(val json: String)

    fun n1(f: Float): Raw = if (f.isNaN() || f.isInfinite()) Raw("null") else Raw((Math.round(f * 10.0) / 10.0).toString())
    fun n3(f: Float): Raw = if (f.isNaN() || f.isInfinite()) Raw("null") else Raw((Math.round(f * 1000.0) / 1000.0).toString())
    fun rect(x: Float, y: Float, w: Float, h: Float): List<Raw> = listOf(n1(x), n1(y), n1(w), n1(h))
    fun region(r: TranslationRegion?): List<Raw>? = r?.let { rect(it.x, it.y, it.width, it.height) }
    fun fracs(list: List<Float>): List<Raw> = list.map(::n3)

    /** Logs [fields] once per distinct [key] for this [memo]. [fields] is only built when the key changed. */
    inline fun logIfChanged(memo: CronosFitLogMemo, key: String, fields: () -> Map<String, Any?>) {
        if (memo.lastKey == key) return
        memo.lastKey = key
        try {
            emit(fields())
        } catch (t: Throwable) {
            Log.w(TAG, "dump failed: $t")
        }
    }

    fun emit(fields: Map<String, Any?>) {
        val id = seq.incrementAndGet()
        val sb = StringBuilder(1024)
        sb.append("{\"seq\":").append(id).append(",\"ts\":").append(System.currentTimeMillis())
        for ((k, v) in fields) {
            sb.append(',')
            quote(k, sb)
            sb.append(':')
            write(v, sb)
        }
        sb.append('}')
        val payload = sb.toString()
        if (payload.toByteArray(Charsets.UTF_8).size <= MAX_LINE_BYTES) {
            Log.d(TAG, payload)
            return
        }
        // Too long for one logcat line (~4 KB): numbered chunks sharing id == seq; concatenate "data" in order.
        val chunks = ArrayList<String>()
        var start = 0
        while (start < payload.length) {
            var end = (start + CHUNK_CHARS).coerceAtMost(payload.length)
            if (end < payload.length && Character.isHighSurrogate(payload[end - 1])) end--
            chunks += payload.substring(start, end)
            start = end
        }
        chunks.forEachIndexed { i, chunk ->
            val line = StringBuilder(chunk.length + 64)
            line.append("{\"id\":").append(id).append(",\"part\":").append(i + 1)
                .append(",\"of\":").append(chunks.size).append(",\"data\":")
            quote(chunk, line)
            line.append('}')
            Log.d(TAG, line.toString())
        }
    }

    private fun write(v: Any?, sb: StringBuilder) {
        when (v) {
            null -> sb.append("null")
            is Raw -> sb.append(v.json)
            is String -> quote(v, sb)
            is Boolean -> sb.append(v)
            is Int -> sb.append(v)
            is Long -> sb.append(v)
            is Float -> sb.append(n1(v).json)
            is Double -> sb.append(n1(v.toFloat()).json)
            is Map<*, *> -> {
                sb.append('{')
                var first = true
                for ((k, value) in v) {
                    if (!first) sb.append(',')
                    first = false
                    quote(k.toString(), sb)
                    sb.append(':')
                    write(value, sb)
                }
                sb.append('}')
            }
            is Iterable<*> -> {
                sb.append('[')
                var first = true
                for (item in v) {
                    if (!first) sb.append(',')
                    first = false
                    write(item, sb)
                }
                sb.append(']')
            }
            else -> quote(v.toString(), sb)
        }
    }

    private fun quote(s: String, sb: StringBuilder) {
        sb.append('"')
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (c < ' ') sb.append(String.format(java.util.Locale.ROOT, "\\u%04x", c.code)) else sb.append(c)
            }
        }
        sb.append('"')
    }
}

/**
 * Fields common to every path. Coordinates are PAGE pixels (the page image's own pixel grid, the same space
 * as [TranslationBlock.x] / layoutRegion).
 */
internal fun cronosFitBase(
    path: String,
    block: TranslationBlock,
    region: TranslationRegion,
    regionFromOverride: Boolean,
    acrossSlices: Boolean,
    scaleFactor: Float,
    pageWidth: Float,
    pageHeight: Float,
    pageInfo: CronosFitPageInfo?,
    blockIndex: Int,
    text: String,
    density: Density,
): LinkedHashMap<String, Any?> {
    val m = LinkedHashMap<String, Any?>()
    m["path"] = path
    m["page"] = linkedMapOf(
        "w" to pageWidth,
        "h" to pageHeight,
        "viewer" to pageInfo?.viewer,
        "chapterId" to pageInfo?.chapterId,
        "chapterName" to pageInfo?.chapterName,
        "pageIndex" to pageInfo?.pageIndex,
    )
    m["scale"] = CronosFitLog.n3(scaleFactor)
    m["density"] = CronosFitLog.n3(density.density)
    m["fontScale"] = CronosFitLog.n3(density.fontScale)
    m["blk"] = linkedMapOf(
        "idx" to blockIndex,
        "src" to CronosFitLog.rect(block.x, block.y, block.width, block.height),
        "srcRegions" to block.sourceRegions.map { CronosFitLog.region(it) },
        "layoutRaw" to CronosFitLog.region(block.layoutRegion),
        "region" to CronosFitLog.region(region),
        "regionFromOverride" to regionFromOverride,
        "acrossSlices" to acrossSlices,
        "balloon" to block.balloonDetected,
        "type" to block.regionType,
        "fontStyle" to block.fontStyle,
        "angle" to block.angle,
        "symH" to block.symHeight,
        "symW" to block.symWidth,
        "pageSymH" to block.pageFontSymHeight,
        "fontSymH" to runCatching { block.fontSourceSymHeight() }.getOrNull(),
        "serverBalloon" to block.serverBalloon,
        "serverPanel" to block.serverPanel,
        "readingOrder" to block.readingOrder,
        "customized" to block.layoutCustomized,
        "geomV" to block.geometryVersion,
        "hasBg" to (block.backgroundColor != null),
    )
    m["orig"] = block.text
    m["text"] = text
    return m
}

/**
 * Re-measures the lines exactly as [ShapedContourLines] lays them out, returning per-line geometry in PAGE px.
 * Mirrors: Column(width = outerW) at (0, placedY); per row a Box at x = round(outerW * band.left),
 * width = round(max(outerW * band.width, 4)), content centred; Text unbounded-width, single line.
 */
internal fun cronosFitContourLines(
    textMeasurer: TextMeasurer,
    style: TextStyle,
    lines: List<String>,
    leftFracs: List<Float>,
    rightFracs: List<Float>,
    outerW: Int,
    outerH: Int,
    yOffsetPx: Float,
    lineHeightPx: Float,
    placedY: Int,
    regionX: Float,
    regionY: Float,
    horizontalPaddingPx: Float,
    solverWidth: (String) -> Float,
    anchorXFraction: Float? = null,
): List<Map<String, Any?>> {
    val safeHeight = outerH.coerceAtLeast(1).toFloat()
    val startY = yOffsetPx.coerceIn(0f, (safeHeight - lines.size * lineHeightPx).coerceAtLeast(0f))
    var rowTop = placedY.toFloat()
    return lines.mapIndexed { idx, line ->
        val yTopFrac = ((startY + idx * lineHeightPx) / safeHeight).coerceIn(0f, 1f)
        val yBotFrac = ((startY + (idx + 1) * lineHeightPx) / safeHeight).coerceIn(0f, 1f)
        val slice = BalloonTextShaper.bandSpan(leftFracs, rightFracs, yTopFrac, yBotFrac)
        val sliceLeft = (outerW * slice.leftFraction).roundToInt()
        val sliceW = (outerW * slice.widthFraction).coerceAtLeast(4f).roundToInt()
        val r = textMeasurer.measure(text = line, style = style, softWrap = false, maxLines = 1)
        val textW = r.size.width
        val rowH = r.size.height
        val textX = if (anchorXFraction == null || textW >= sliceW) {
            sliceLeft + (sliceW - textW) / 2f
        } else {
            sliceLeft + (anchorXFraction * outerW - outerW * slice.leftFraction - textW / 2f).roundToInt()
                .coerceIn(0, sliceW - textW).toFloat()
        }
        val inkL = if (r.lineCount > 0) r.getLineLeft(0) else 0f
        val inkR = if (r.lineCount > 0) r.getLineRight(0) else textW.toFloat()
        val out = linkedMapOf<String, Any?>(
            "s" to line,
            "w" to (inkR - inkL),
            "wBox" to textW,
            "wSolver" to solverWidth(line),
            "avail" to (outerW * slice.widthFraction - horizontalPaddingPx).coerceAtLeast(8f),
            "bandL" to (regionX + sliceLeft),
            "bandR" to (regionX + sliceLeft + sliceW),
            "x0" to (regionX + textX + inkL),
            "x1" to (regionX + textX + inkR),
            "y0" to (regionY + rowTop),
            "y1" to (regionY + rowTop + rowH),
            "base" to (regionY + rowTop + r.firstBaseline),
            "bandY0" to (regionY + startY + idx * lineHeightPx),
            "bandY1" to (regionY + startY + (idx + 1) * lineHeightPx),
        )
        rowTop += rowH
        out
    }
}

/** The style [ShapedContourLines] draws with (outside LocalTextStyle is the same as [base]). */
internal fun cronosFitContourStyle(
    base: TextStyle,
    fontSizeSp: Float,
    lineHeightSp: Float,
    fontFamily: FontFamily,
    fontWeight: FontWeight,
    fontStyle: FontStyle,
): TextStyle = translationTextStyle(base, fontSizeSp.roundToInt().coerceAtLeast(2), fontFamily).copy(
    fontSize = fontSizeSp.sp,
    lineHeight = lineHeightSp.sp,
    fontWeight = fontWeight,
    fontStyle = fontStyle,
)

/**
 * Re-measures the plain-box [TranslationText] as laid out in the final Box: text box of width [innerW],
 * height = paragraph height capped at [outerH], centred in the outer W x H box (Alignment.Center rounding).
 * Returns (textBox page rect, line list, layout result).
 */
internal fun cronosFitBoxLines(
    textMeasurer: TextMeasurer,
    style: TextStyle,
    text: String,
    innerW: Int,
    outerW: Int,
    outerH: Int,
    regionX: Float,
    regionY: Float,
): Triple<List<CronosFitLog.Raw>, List<Map<String, Any?>>, TextLayoutResult> {
    val w = innerW.coerceIn(0, outerW.coerceAtLeast(0))
    val r = textMeasurer.measure(
        text = text,
        style = style,
        overflow = TextOverflow.Clip,
        softWrap = true,
        constraints = Constraints(minWidth = w, maxWidth = w, maxHeight = outerH.coerceAtLeast(0)),
    )
    val textH = r.size.height
    val textX = ((outerW - r.size.width) / 2f).roundToInt()
    val textY = ((outerH - textH) / 2f).roundToInt()
    val lines = (0 until r.lineCount).map { i ->
        val l = r.getLineLeft(i)
        val rr = r.getLineRight(i)
        linkedMapOf<String, Any?>(
            "s" to text.substring(r.getLineStart(i), r.getLineEnd(i, visibleEnd = true)),
            "w" to (rr - l),
            "x0" to (regionX + textX + l),
            "x1" to (regionX + textX + rr),
            "y0" to (regionY + textY + r.getLineTop(i)),
            "y1" to (regionY + textY + r.getLineBottom(i)),
            "base" to (regionY + textY + r.getLineBaseline(i)),
        )
    }
    val box = CronosFitLog.rect(regionX + textX, regionY + textY, r.size.width.toFloat(), textH.toFloat())
    return Triple(box, lines, r)
}
