package eu.kanade.translation.presentation

/**
 * Fork: where a word may be split at the end of a line, between syllables ("tra-ba-lho", "pers-pec-ti-va",
 * "car-ro"), following Portuguese rules (also fine for Spanish/Italian). Consonant clusters that open a
 * syllable together (bl, br, ch, lh, nh, tr, ...) are never separated, vowels next to each other are never
 * separated (diphthongs), and at least two letters stay on each side.
 */
internal object SyllableBreaker {

    private const val VOWELS = "aeiouáéíóúâêôãõàüy"
    private val onsets = setOf(
        "bl", "br", "cl", "cr", "dr", "fl", "fr", "gl", "gr", "pl", "pr", "tl", "tr", "vr",
        "ch", "lh", "nh", "qu", "gu",
    )

    /** Indexes i where the word can break as word[0, i) + "-" / word[i, end). */
    fun breakPoints(word: String): List<Int> {
        val lower = word.lowercase()
        val n = lower.length
        val vowel = BooleanArray(n) { i ->
            val c = lower[i]
            c in VOWELS &&
                // the u in "que/qui/gue/gui" is part of the consonant
                !(c == 'u' && i > 0 && lower[i - 1] in "qg" && i + 1 < n && lower[i + 1] in "eiéí")
        }
        val points = ArrayList<Int>()
        var i = 0
        while (i < n) {
            // a run of consonant letters between two vowels
            if (!vowel[i] && lower[i].isLetter() && i > 0 && vowel[i - 1]) {
                var j = i
                while (j < n && lower[j].isLetter() && !vowel[j]) j++
                if (j < n && vowel[j]) {
                    val cluster = lower.substring(i, j)
                    val cut = when {
                        cluster.length == 1 -> i
                        cluster.takeLast(2) in onsets -> j - 2
                        else -> j - 1
                    }
                    points += cut
                }
                i = j
            } else {
                // after an existing hyphen the word can break without adding another one
                if (lower[i] == '-' && i + 1 < n) points += i + 1
                i++
            }
        }
        // a drawn-out sound ("AAAAAH", "NOOOOO") may break inside its run of repeated letters
        var r = 0
        while (r < n) {
            var e = r
            while (e + 1 < n && lower[e + 1] == lower[r] && lower[r].isLetter()) e++
            if (e - r + 1 >= 4) points += ((r + 2)..(e - 1))
            r = e + 1
        }
        return points.distinct().sorted().filter { p ->
            word.substring(0, p).count(Char::isLetter) >= 2 && word.substring(p).count(Char::isLetter) >= 2
        }
    }
}
