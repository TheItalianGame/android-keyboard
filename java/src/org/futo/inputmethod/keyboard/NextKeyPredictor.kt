package org.futo.inputmethod.keyboard

import kotlin.math.ln

/** Projects scored on-device LM completions onto the next character, off the touch path. */
class NextKeyPredictor {
    class Request internal constructor(
        internal val owner: NextKeyPredictor,
        internal val epoch: Long,
        internal val sequence: Long,
        internal val prefix: String,
    )

    data class Completion(val word: String, val weight: Float)

    private var epoch = 0L
    private var sequence = 0L
    private var acceptedSequence = -1L
    private var prefix = ""
    private var enabled = false
    private var nextWords = emptyList<Completion>()
    private var completions = emptyList<Completion>()
    @Volatile private var probabilities: Map<Int, Float> = emptyMap()

    @Synchronized
    fun clear() {
        epoch++
        enabled = false
        prefix = ""
        nextWords = emptyList()
        completions = emptyList()
        probabilities = emptyMap()
    }

    @Synchronized
    fun setContext(typedPrefix: String, allowPrediction: Boolean) {
        if (!allowPrediction) {
            clear()
            return
        }
        // A new word, deletion or cursor edit invalidates outstanding inference requests.
        if (!enabled || typedPrefix.isEmpty() || !typedPrefix.startsWith(prefix, true)) {
            clear()
        }
        enabled = true
        prefix = typedPrefix
        rebuildProbabilities()
    }

    @Synchronized
    fun request(typedPrefix: String): Request? =
        if (enabled && typedPrefix.equals(prefix, true)) {
            Request(this, epoch, ++sequence, prefix)
        } else null

    @Synchronized
    fun accept(request: Request, results: List<Completion>) {
        if (request.owner !== this || !enabled || request.epoch != epoch
            || request.sequence < acceptedSequence || !prefix.startsWith(request.prefix, true)) return
        acceptedSequence = request.sequence
        val scored = results.filter { it.weight.isFinite() && it.weight > 0.0f }
        if (request.prefix.isEmpty()) nextWords = scored else completions = scored
        rebuildProbabilities()
    }

    private fun rebuildProbabilities() {
        // Retain the preceding context's next-word forecast while tap-based decoding catches up.
        val forecast = project(nextWords)
        val evidence = project(completions)
        probabilities = when {
            forecast.isEmpty() -> evidence
            evidence.isEmpty() -> forecast
            else -> (forecast.keys + evidence.keys).associateWith {
                ((forecast[it] ?: 0f) + (evidence[it] ?: 0f)) / 2f
            }
        }
    }

    private fun project(words: List<Completion>): Map<Int, Float> {
        val weights = mutableMapOf<Int, Double>()
        var total = 0.0
        for ((word, weight) in words) {
            // Corrections of already typed letters are not next-letter evidence.
            if (!word.startsWith(prefix, true)) continue
            total += weight
            // End-of-word mass stays in the denominator; a rare extension must not get 100%.
            if (word.length <= prefix.length) continue
            val code = Character.toLowerCase(word.codePointAt(prefix.length))
            if (Character.isLetterOrDigit(code)) {
                weights[code] = (weights[code] ?: 0.0) + weight
            }
        }
        return if (total > 0.0) weights.mapValues { (it.value / total).toFloat() }
            else emptyMap()
    }

    fun snapshot(): Map<Int, Float> = probabilities
}

/** A bounded language prior combined with normalized distance from the learned touch center. */
object AdaptiveKeyScoring {
    @JvmStatic
    fun score(dx: Float, dy: Float, horizontalGrowth: Float, verticalGrowth: Float,
              probability: Float, dictionaryFallback: Boolean): Float {
        val x = dx / (1.0f + horizontalGrowth * 1.4f)
        val y = dy / (1.0f + verticalGrowth * 1.4f)
        val prior = if (probability > 0.0f) {
            (0.08f * ln(1.0f + 12.0f * probability.coerceIn(0.0f, 1.0f))).coerceAtMost(0.22f)
        } else if (dictionaryFallback) 0.035f else 0.0f
        return x * x + y * y - prior
    }
}
