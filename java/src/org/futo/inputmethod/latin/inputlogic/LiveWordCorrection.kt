package org.futo.inputmethod.latin.inputlogic

/** Editor presentation for one tap-composed word. WordComposer owns the original input. */
class LiveWordCorrection {
    data class Preview(val raw: String, val display: String)
    @Volatile var preview: Preview? = null
        private set
    @Volatile var rejected = false
        private set

    fun reset() {
        preview = null
        rejected = false
    }

    fun reject() {
        preview = null
        rejected = true
    }

    /** Keep the displayed correction stable as another letter arrives, pending fresh inference. */
    fun append(raw: String): String {
        val old = preview ?: return raw
        preview = if (eligible(raw) && raw.startsWith(old.raw)) {
            Preview(raw, old.display + raw.substring(old.raw.length))
        } else null
        return preview?.display ?: raw
    }

    fun consider(raw: String, candidate: String, topWeight: Float, competitor: Float,
                 literalMass: Float = competitor, knownWord: Boolean = false): Boolean {
        val shortWord = raw.length == 3
        val margin = when {
            preview != null || shortWord || knownWord -> 12f
            raw.length >= 5 -> 3f
            else -> 6f
        }
        if (rejected || !eligible(raw) || !eligible(candidate) || !topWeight.isFinite()
            || !competitor.isFinite() || competitor < 0f || !literalMass.isFinite()
            || topWeight < (if (shortWord || knownWord) 0.7f else 0.05f)
            || topWeight < competitor * margin || topWeight < literalMass * 6f) return false
        if (raw.equals(candidate, true)) {
            if (preview == null) return false
            preview = null
            return true
        }
        // A completed prefix may contain an accidental repeated final tap (e.g. "helloo").
        val repeatedEnd = raw.length == candidate.length + 1 && raw.startsWith(candidate, true)
            && raw.last().equals(candidate.last(), ignoreCase = true)
        if (candidate.startsWith(raw, true) || (raw.startsWith(candidate, true) && !repeatedEnd)
            || editDistance(raw.lowercase(), candidate.lowercase()) > (if (shortWord) 1 else 2)) return false
        if (preview?.display == candidate) return false
        preview = Preview(raw, candidate)
        return true
    }

    companion object {
        private fun eligible(word: String): Boolean = word.length in 3..40 &&
            word.all { it.isLetter() } && word.drop(1).none { it.isUpperCase() }

        // Optimal string alignment includes insertions, deletions, substitutions and adjacent swaps.
        private fun editDistance(a: String, b: String): Int {
            val d = Array(a.length + 1) { i -> IntArray(b.length + 1) { j -> if (i == 0) j else i } }
            for (i in 1..a.length) for (j in 1..b.length) {
                d[i][j] = minOf(d[i - 1][j] + 1, d[i][j - 1] + 1,
                    d[i - 1][j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                    d[i][j] = minOf(d[i][j], d[i - 2][j - 2] + 1)
                }
            }
            return d[a.length][b.length]
        }
    }
}
