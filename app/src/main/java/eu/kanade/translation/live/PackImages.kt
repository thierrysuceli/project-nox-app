package eu.kanade.translation.live

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.util.Base64
import eu.kanade.translation.model.PageTranslation
import java.io.ByteArrayOutputStream

/**
 * Fork: the cleanup patches of a pack, made small for sharing. On the phone they are lossless PNG (about
 * 20 KB each, almost all of a chapter's weight); in a pack they go as lossy WebP, about a tenth of that and
 * hard to tell apart on a scan. The reader decodes either.
 */
internal object PackImages {
    /** First try; a chapter still too big for the cloud goes again a bit blurrier. */
    const val QUALITY = 80
    const val QUALITY_SMALLER = 50

    fun shrink(pages: Map<String, PageTranslation>, quality: Int = QUALITY): Map<String, PageTranslation> = pages.mapValues { (_, page) ->
        if (page.blocks.none { !it.aotPatchBase64.isNullOrBlank() }) return@mapValues page
        page.copy(
            blocks = page.blocks.map { block ->
                val patch = block.aotPatchBase64
                if (patch.isNullOrBlank()) block else block.copy(aotPatchBase64 = toWebp(patch, quality) ?: patch)
            }.toMutableList(),
        )
    }

    /** The patch as WebP, or null when it can't be read or WebP isn't smaller. */
    private fun toWebp(base64: String, quality: Int): String? = runCatching {
        val bytes = Base64.decode(base64, Base64.DEFAULT)
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        val out = ByteArrayOutputStream()
        val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            @Suppress("DEPRECATION")
            Bitmap.CompressFormat.WEBP
        }
        bitmap.compress(format, quality, out)
        bitmap.recycle()
        out.toByteArray().takeIf { it.size < bytes.size }?.let { Base64.encodeToString(it, Base64.NO_WRAP) }
    }.getOrNull()
}
