package eu.kanade.translation.live

import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.translation.translator.TextTranslatorLanguage
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.translation.TranslationPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** Fork: whether a manga's chapters can be read online with real-time translation. */
object LiveTranslateAvailability {

    /** True for online sources in a language other than the translation target (e.g. English -> Portuguese). */
    fun canLiveTranslate(manga: Manga): Boolean = runCatching {
        val source = Injekt.get<SourceManager>().get(manga.source) as? HttpSource ?: return false
        val sourceLang = source.lang.baseCode()
        if (sourceLang.isEmpty()) return false
        val target = TextTranslatorLanguage.fromPref(Injekt.get<TranslationPreferences>().translateToLanguage())
        sourceLang != target.code.baseCode()
    }.getOrDefault(false)

    private fun String.baseCode() = trim().lowercase().substringBefore('-').substringBefore('_')
}
