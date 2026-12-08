package eu.kanade.translation.presentation

import android.annotation.SuppressLint
import android.os.SystemClock
import eu.kanade.tachiyomi.BuildConfig

/**
 * Layout rules that were measured before being adopted (see CHANGELOG-CRONOS.md, 0.1.0-alpha.4). Each has a fixed
 * default; a DEBUG build can flip one for an A/B test without a rebuild: `adb shell setprop debug.cronos.<name> 0|1`.
 *  - anchor / anchorx: the translated text is centred where the original text was (vertical / horizontal)
 *  - margin: one safety margin around the text instead of several stacked ones
 *  - wall: on rows where the balloon outline has more than one stretch, the text stays in the original text's one
 *  - caps, slice: tried, no measured gain; off
 */
object CronosExp {
    private val defaults = mapOf("anchor" to true, "anchorx" to true, "margin" to true, "wall" to true, "wallbox" to true)
    private val cache = HashMap<String, Pair<Long, Boolean>>()

    @SuppressLint("PrivateApi")
    @Synchronized
    fun on(name: String): Boolean {
        val default = defaults[name] ?: false
        if (!BuildConfig.DEBUG) return default
        val now = SystemClock.elapsedRealtime()
        cache[name]?.let { (at, value) -> if (now - at < 2_000) return value }
        val value = runCatching {
            val cls = Class.forName("android.os.SystemProperties")
            when (cls.getMethod("get", String::class.java, String::class.java).invoke(null, "debug.cronos.$name", "")) {
                "1" -> true
                "0" -> false
                else -> default
            }
        }.getOrDefault(default)
        cache[name] = now to value
        return value
    }

    /** Share of cased letters that are upper case, or null when the text has fewer than 3 cased letters. */
    fun upperShare(text: String): Float? {
        val letters = text.filter { it.isUpperCase() || it.isLowerCase() }
        if (letters.length < 3) return null
        return letters.count { it.isUpperCase() }.toFloat() / letters.length
    }
}
