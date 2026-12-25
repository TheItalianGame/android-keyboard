package org.futo.inputmethod.keyboard

import org.junit.Assert.*
import org.junit.Test

class NextKeyPredictorTest {
    private fun predictor(prefix: String, vararg words: Pair<String, Float>): NextKeyPredictor =
        NextKeyPredictor().apply {
            setContext(prefix, true)
            accept(request(prefix)!!, words.map { NextKeyPredictor.Completion(it.first, it.second) })
        }

    @Test fun weightsNextLettersByModelMass() {
        val model = predictor("th", "the" to 0.6f, "there" to 0.2f, "this" to 0.2f)
        assertEquals(0.8f, model.snapshot()['e'.code]!!, 0.0001f)
        assertEquals(0.2f, model.snapshot()['i'.code]!!, 0.0001f)
    }

    @Test fun endOfWordMassDoesNotTurnRareExtensionsIntoCertainties() {
        val model = predictor("the", "the" to 0.9f, "there" to 0.1f)
        assertEquals(0.1f, model.snapshot()['r'.code]!!, 0.0001f)
    }

    @Test fun excludesCorrectionsAndInvalidWeights() {
        val model = predictor("th", "that" to 1.0f, "cat" to 100.0f,
            "this" to Float.NaN, "the" to Float.POSITIVE_INFINITY, "those" to -1.0f)
        assertEquals(mapOf('a'.code to 1.0f), model.snapshot())
    }

    @Test fun canConditionExistingCompletionsImmediatelyAfterAnotherTap() {
        val model = predictor("t", "the" to 0.6f, "this" to 0.3f, "to" to 0.1f)
        model.setContext("th", true)
        assertEquals(2.0f / 3.0f, model.snapshot()['e'.code]!!, 0.0001f)
        assertFalse(model.snapshot().containsKey('o'.code))
    }

    @Test fun delayedResultCanFollowAnExtendedPrefix() {
        val model = NextKeyPredictor()
        model.setContext("t", true)
        val request = model.request("t")!!
        model.setContext("th", true)
        model.accept(request, listOf(NextKeyPredictor.Completion("the", 1.0f)))
        assertEquals(mapOf('e'.code to 1.0f), model.snapshot())
    }

    @Test fun deletionOrFieldChangeRejectsOldInferenceEvenAtSamePrefix() {
        for (fieldChange in listOf(false, true)) {
            val model = NextKeyPredictor()
            model.setContext("th", true)
            val stale = model.request("th")!!
            if (fieldChange) model.clear() else model.setContext("t", true)
            model.setContext("th", true)
            model.accept(stale, listOf(NextKeyPredictor.Completion("the", 1.0f)))
            assertTrue(model.snapshot().isEmpty())
        }
    }

    @Test fun olderInferenceCannotOverwriteNewerResults() {
        val model = NextKeyPredictor()
        model.setContext("th", true)
        val old = model.request("th")!!
        val new = model.request("th")!!
        model.accept(new, listOf(NextKeyPredictor.Completion("this", 1.0f)))
        model.accept(old, listOf(NextKeyPredictor.Completion("the", 1.0f)))
        assertEquals(mapOf('i'.code to 1.0f), model.snapshot())
    }

    @Test fun disablingPredictionClearsResultsAndRejectsPendingRequests() {
        val model = predictor("th", "the" to 1.0f)
        val old = model.request("th")!!
        model.setContext("th", false)
        model.accept(old, listOf(NextKeyPredictor.Completion("the", 1.0f)))
        assertTrue(model.snapshot().isEmpty())
        assertNull(model.request("th"))
    }

    @Test fun nextWordPredictionsCanBeConditionedOnFirstLetter() {
        val model = predictor("", "Hello" to 0.6f, "World" to 0.4f)
        assertEquals(0.6f, model.snapshot()['h'.code]!!, 0.0001f)
        model.setContext("H", true)
        assertEquals(mapOf('e'.code to 1.0f), model.snapshot())
    }

    @Test fun previousWordsStillInformNextTapWhenTapDecoderOnlyReturnsLiteral() {
        val model = predictor("", "you" to .9f, "yes" to .1f)
        model.setContext("y", true)
        model.accept(model.request("y")!!, listOf(NextKeyPredictor.Completion("y", 1f)))
        assertEquals(.9f, model.snapshot()['o'.code]!!, .0001f)
    }

    @Test fun casingAndSupplementaryCharactersUseCodePoints() {
        val model = predictor("T", "THE" to 1.0f)
        assertEquals(mapOf('h'.code to 1.0f), model.snapshot())
        val letter = 0x10428
        val unicode = predictor("a", "a${String(Character.toChars(letter))}" to 1.0f)
        assertEquals(mapOf(letter to 1.0f), unicode.snapshot())
    }

    private fun score(x: Float, probability: Float = 0.0f, growth: Float = 0.0f) =
        AdaptiveKeyScoring.score(x, 0.0f, growth, 0.0f, probability, false)

    @Test fun predictionHelpsAtABoundaryButCannotStealACenterTap() {
        assertTrue(score(-0.54f, 0.9f) < score(0.46f, 0.1f))
        assertTrue(score(0.0f) < score(-1.0f, 1.0f))
        assertTrue(score(0.0f) < score(-0.7f, 1.0f, 0.25f))
    }

    @Test fun learnedOffsetChangesWhichKeyWins() {
        // Touch at x=.46 between centers 0 and 1: the left key normally wins.
        assertTrue(score(0.46f) < score(-0.54f))
        // A right key with a learned .2-key leftward offset now wins the same tap.
        assertTrue(score(-0.54f + 0.2f) < score(0.46f))
    }
}
