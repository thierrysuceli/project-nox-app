package eu.kanade.translation.recognizer.online

import eu.kanade.translation.model.ServerPatch
import eu.kanade.translation.recognizer.OcrBalloon
import eu.kanade.translation.recognizer.OcrPage
import eu.kanade.translation.recognizer.OcrPoint
import eu.kanade.translation.recognizer.PaddleTextBlockMapper
import eu.kanade.translation.recognizer.ServerBalloonGeometry
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import org.json.JSONArray
import org.json.JSONObject

/**
 * Fork: turns the PC OCR server's JSON (/ocr and /refino) into an [OcrPage]. Every field beyond the
 * original ones is optional, so older servers keep working.
 */
internal object PcServerResponseParser {

    fun parse(
        json: JSONObject,
        language: TextRecognizerLanguage,
        corrections: Map<String, String> = emptyMap(),
    ): OcrPage {
        val width = json.getInt("largura")
        val height = json.getInt("altura")
        val lines = json.optJSONArray("linhas")?.objects().orEmpty().mapNotNull { line ->
            val raw = line.getString("texto")
            PaddleTextBlockMapper.map(
                text = corrections[raw] ?: raw,
                confidence = line.optDouble("confianca", 1.0).toFloat(),
                points = line.getJSONArray("caixa").points(),
                pageWidth = width,
                sourceLanguage = language,
            )?.copy(
                textColor = line.optString("cor").parseHexColor(),
                outlineColor = line.optString("contorno").parseHexColor(),
                balloonIndex = line.optIntOrNull("balao"),
                panel = line.optIntOrNull("quadro"),
                readingOrder = line.optIntOrNull("ordem"),
                soundEffect = line.optString("tipo").equals("sfx", ignoreCase = true),
                fontStyle = line.optString("fonte_estilo").trim().lowercase().takeIf { it.isNotEmpty() },
                gradientTop = line.optString("cor_topo").parseHexColor(),
                gradientBottom = line.optString("cor_base").parseHexColor(),
                outlineWidth = line.optPositiveFloat("contorno_px", MAX_OUTLINE_PX),
                caption = line.optBoolean("legenda", false),
            )
        }
        val balloons = json.optJSONArray("baloes")?.objects()?.map { b ->
            OcrBalloon(
                polygon = b.getJSONArray("contorno").points(),
                confidence = b.optDouble("confianca", 1.0).toFloat(),
                backgroundColor = b.optString("fundo").parseHexColor(),
                textColor = b.optString("texto").parseHexColor(),
                kind = b.optString("tipo").takeIf { it.isNotBlank() },
            )
        }.orEmpty()
        val patches = json.optJSONArray("remendos")?.objects()?.mapNotNull { p ->
            val box = p.getJSONArray("caixa")
            val png = p.optString("png")
            if (png.isBlank()) return@mapNotNull null
            ServerPatch(box.getInt(0), box.getInt(1), box.getInt(2), box.getInt(3), png)
        }.orEmpty()
        val panels = json.optJSONArray("quadros")?.let { arr ->
            (0 until arr.length()).mapNotNull { i ->
                val q = arr.optJSONArray(i) ?: return@mapNotNull null
                if (q.length() < 4) null else (0 until 4).map { q.getDouble(it).toFloat() }
            }
        }.orEmpty()
        // Fork: two touching balloons the model returned as one outline are split at their narrow waist.
        val (splitBalloons, splitLines) = ServerBalloonGeometry.splitPinched(balloons, lines)
        return OcrPage(
            width = width,
            height = height,
            blocks = splitLines,
            balloons = splitBalloons,
            patches = patches,
            layout = json.optString("layout").takeIf { it.isNotBlank() },
            refineId = json.optString("refino_id").takeIf { it.isNotBlank() && json.optString("layout") == "pendente" },
            panels = panels,
            textCorrections = corrections,
        )
    }

    /** "#rrggbb" -> opaque ARGB. */
    fun String.parseHexColor(): Int? =
        removePrefix("#").takeIf { it.length == 6 }?.toIntOrNull(16)?.let { it or 0xFF000000.toInt() }

    private fun JSONObject.optIntOrNull(key: String): Int? =
        if (has(key) && !isNull(key)) optInt(key, Int.MIN_VALUE).takeIf { it != Int.MIN_VALUE } else null

    /** Fork: optional number in (0, [max]]; absent, null, garbage or out of range = null. */
    private fun JSONObject.optPositiveFloat(key: String, max: Float): Float? =
        if (has(key) && !isNull(key)) optDouble(key, Double.NaN).toFloat().takeIf { it.isFinite() && it > 0f && it <= max } else null

    /** An outline thicker than this (page px) is a measuring error, not lettering. */
    private const val MAX_OUTLINE_PX = 64f

    private fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }

    private fun JSONArray.points(): List<OcrPoint> = (0 until length()).map {
        val p = getJSONArray(it)
        OcrPoint(p.getDouble(0).toFloat(), p.getDouble(1).toFloat())
    }
}
