package eu.kanade.translation.recognizer

import android.net.Uri
import eu.kanade.translation.detection.DbnetAssociationMetadata
import eu.kanade.translation.detection.DbnetCleanupMask
import eu.kanade.translation.model.ServerPatch
import java.io.InputStream

data class OcrPoint(
    val x: Float,
    val y: Float,
)

data class OcrTextBlock(
    val text: String,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val symbolWidth: Float,
    val symbolHeight: Float,
    val angle: Float,
    val confidence: Float? = null,
    val dbnetCleanupMask: DbnetCleanupMask? = null,
    /** Fork: original lettering color and outline color (ARGB) measured on the PC server; null = unknown. */
    val textColor: Int? = null,
    val outlineColor: Int? = null,
    /** Fork: PC server layout hints, all optional: balloon index ("balao"), panel ("quadro"), reading order ("ordem"). */
    val balloonIndex: Int? = null,
    val panel: Int? = null,
    val readingOrder: Int? = null,
    /** Fork: the server marked the line as a sound effect ("tipo": "sfx"). */
    val soundEffect: Boolean = false,
    /** Fork: lettering style from the server ("normal", "grito", "manuscrita", "narracao", "sfx"); null = unknown. */
    val fontStyle: String? = null,
    /** Fork: ink color (ARGB) at the top and bottom of the original lettering, for gradient lettering. */
    val gradientTop: Int? = null,
    val gradientBottom: Int? = null,
    /** Fork: visible outline thickness of the original lettering, in page pixels ("contorno_px"). */
    val outlineWidth: Float? = null,
    /** Fork: big title/logo lettering the server left unerased ("legenda": true): shown as a small caption. */
    val caption: Boolean = false,
)

data class OcrPage(
    val width: Int,
    val height: Int,
    val blocks: List<OcrTextBlock>,
    val metrics: OcrPerformanceMetrics? = null,
    val dbnetAssociation: DbnetAssociationMetadata? = null,
    /** Speech balloons found by a segmentation model (e.g. the PC OCR server); empty = unknown. */
    val balloons: List<OcrBalloon> = emptyList(),
    /** Pieces of the page with the text already erased by the PC server (keeps balloon borders intact). */
    val patches: List<ServerPatch> = emptyList(),
    /** Fork: PC server layout state: "pronto", "pendente" (a better layout comes later at [refineId]) or "off". */
    val layout: String? = null,
    val refineId: String? = null,
    /** Fork: panels in reading order (x1, y1, x2, y2), from the PC server; empty = unknown. */
    val panels: List<List<Float>> = emptyList(),
    /** Fork: raw OCR text -> text corrected by the vision model, re-applied when the refined layout arrives. */
    val textCorrections: Map<String, String> = emptyMap(),
)

/** Exact outline of one speech balloon, in page pixels. */
data class OcrBalloon(
    val polygon: List<OcrPoint>,
    val confidence: Float,
    /** Balloon fill and lettering colors (ARGB) measured on the PC server; null = unknown. */
    val backgroundColor: Int? = null,
    val textColor: Int? = null,
    /** "caixa" (rectangle: narration/system window), "grito" (spiky/hatched) or "fala"; null = unknown. */
    val kind: String? = null,
)

data class OcrPerformanceMetrics(
    val initializationTimeMs: Long,
    val ocrTimeMs: Long,
    val totalTimeMs: Long,
    val detectionTimeMs: Long? = null,
    val recognitionTimeMs: Long? = null,
)

class OcrImage(
    val uri: Uri,
    val openInputStream: () -> InputStream,
)
