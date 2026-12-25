package org.futo.inputmethod.latin.inputlogic

import org.junit.Assert.*
import org.junit.Test

class LiveWordCorrectionTest {
    @Test fun ambiguousLiteralAndOrdinaryCompletionsStayLiteral() {
        val word = LiveWordCorrection()
        assertFalse(word.consider("typeig", "typing", .50f, .25f))
        assertFalse(word.consider("typ", "type", .95f, .01f))
        assertFalse(word.consider("type", "types", .95f, .01f))
        assertNull(word.preview)
    }

    @Test fun handlesTwoEditsAndPreservesLiteralAfterUndo() {
        val word = LiveWordCorrection()
        assertTrue(word.consider("typeig", "typing", .85f, .04f))
        assertEquals("typeig", word.preview?.raw)
        assertEquals("typings", word.append("typeigs"))
        assertEquals("typeigs", word.preview?.raw)
        word.reject()
        assertFalse(word.consider("typeigs", "typings", .99f, .001f))
        assertNull(word.preview)
        word.reset()
        assertTrue(word.consider("typeig", "typing", .85f, .04f))
    }

    @Test fun strongerEvidenceRequiredToSwitchOrReturnToLiteral() {
        val word = LiveWordCorrection()
        assertTrue(word.consider("typimg", "typing", .8f, .1f))
        assertFalse(word.consider("typimg", "timing", .8f, .1f))
        assertFalse(word.consider("typimg", "typimg", .8f, .1f))
        assertEquals("typing", word.preview?.display)
        assertTrue(word.consider("typimg", "typimg", .9f, .05f))
        assertNull(word.preview)
    }

    @Test fun replayBundledModelScoresAtQwertyTapLocations() {
        val word = LiveWordCorrection()
        assertFalse(word.consider("typei", "typing", .2643f, .2771f, 0f))
        assertTrue(word.consider("typeig", "typing", .5158f, .1643f, 0f))
        word.reset()
        assertTrue(word.consider("yoi", "you", .9888f, .0024f, 0f))
        word.reset()
        assertFalse(word.consider("yoq", "how", .7807f, .0342f, 0f))
    }

    @Test fun permitsStrongContextForRealWordButPreservesCloseCalls() {
        val word = LiveWordCorrection()
        assertFalse(word.consider("sire", "sure", .76f, .12f, .01f, true))
        assertTrue(word.consider("sire", "sure", .9659f, .0066f, .001f, true))
        word.reset()
        assertTrue(word.consider("whu", "why", .9922f, .0039f, 0f))
        word.reset()
        assertFalse(word.consider("vorrextoons", "corrections", .844f, .7712f, 0f))
    }

    @Test fun correctsRepeatedFinalTapWithoutTruncatingOtherSuffixes() {
        assertTrue(LiveWordCorrection().consider("helloo", "hello", .95f, .03f))
        assertFalse(LiveWordCorrection().consider("hellow", "hello", .95f, .03f))
    }

    @Test fun skipsMixedCaseDigitsAndMultiwordReplacements() {
        for (raw in listOf("typeIg", "type1g", "TypeIG")) {
            assertFalse(LiveWordCorrection().consider(raw, "typing", .9f, .01f))
        }
        assertFalse(LiveWordCorrection().consider("into", "in to", .9f, .01f))
        assertTrue(LiveWordCorrection().consider("Typnig", "Typing", .9f, .01f))
    }
}
