package com.example.voicebrainlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenElementMatcherTest {

    @Test
    fun normalizeStringPreservesMyanmarAndExtendedRangesAndStripsZeroWidth() {
        val raw = "  \u200Bနောက်တစ်ဆင့်\u200D! (Next) \uAA60\uA9E0  "
        val normalized = ScreenElementMatcher.normalizeString(raw)
        assertTrue(normalized.contains("နောက်တစ်ဆင့်"))
        assertTrue(normalized.contains("next"))
        assertTrue(normalized.contains("\uAA60"))
        assertTrue(normalized.contains("\uA9E0"))
        assertTrue(!normalized.contains("\u200B"))
        assertTrue(!normalized.contains("\u200D"))
    }

    @Test
    fun synonymLookupIsBidirectional() {
        val fromEnglish = ScreenElementMatcher.getSynonymsFor("next")
        assertTrue("English -> Burmese expected", fromEnglish.contains("နောက်တစ်ဆင့်"))
        assertTrue(!fromEnglish.contains("next"))

        val fromBurmese = ScreenElementMatcher.getSynonymsFor("နောက်တစ်ဆင့်")
        assertTrue("Burmese -> English expected", fromBurmese.contains("next"))
        assertTrue(fromBurmese.contains("continue"))
        assertTrue(!fromBurmese.contains("နောက်တစ်ဆင့်"))
    }

    @Test
    fun scoredRankingPrefersExactOverStartsWithOverTokenOverContains() {
        val candidates = listOf(
            ScreenElementMatcher.MatchCandidate(1, "Go to next settings", null, null, null, isClickable = true, isEditable = false),
            ScreenElementMatcher.MatchCandidate(2, "Next step guide", null, null, null, isClickable = true, isEditable = false),
            ScreenElementMatcher.MatchCandidate(3, "Next", null, null, null, isClickable = true, isEditable = false),
            ScreenElementMatcher.MatchCandidate(4, "Open nextpage", null, null, null, isClickable = true, isEditable = false)
        )
        assertEquals(2, ScreenElementMatcher.findBestCandidateIndex(candidates, "next"))

        val withoutExact = candidates.filterNot { it.text == "Next" }
        assertEquals(1, ScreenElementMatcher.findBestCandidateIndex(withoutExact, "next"))
    }

    @Test
    fun singleCharNoiseDoesNotMatchSubstring() {
        val candidates = listOf(
            ScreenElementMatcher.MatchCandidate(1, "x", null, null, null, isClickable = true, isEditable = false),
            ScreenElementMatcher.MatchCandidate(2, "a", null, null, null, isClickable = true, isEditable = false),
            ScreenElementMatcher.MatchCandidate(3, "az", null, null, null, isClickable = true, isEditable = false)
        )
        assertEquals(-1, ScreenElementMatcher.findBestCandidateIndex(candidates, "exit"))
        assertEquals(-1, ScreenElementMatcher.findBestCandidateIndex(candidates, "z"))
        // Exact single-character match is still allowed.
        assertEquals(1, ScreenElementMatcher.findBestCandidateIndex(candidates, "a"))
    }

    @Test
    fun preferEditableBonusSelectsEditableField() {
        val candidates = listOf(
            ScreenElementMatcher.MatchCandidate(1, "Search", null, null, null, isClickable = true, isEditable = false),
            ScreenElementMatcher.MatchCandidate(2, "Search", null, "Search", null, isClickable = true, isEditable = true)
        )
        assertEquals(1, ScreenElementMatcher.findBestCandidateIndex(candidates, "Search", preferEditable = true))
    }

    @Test
    fun parsesElementIndicesWithBurmeseDigits() {
        assertEquals(1, ScreenElementMatcher.parseElementIndex("#1"))
        assertEquals(12, ScreenElementMatcher.parseElementIndex("12"))
        assertEquals(3, ScreenElementMatcher.parseElementIndex("နံပါတ် ၃"))
        assertEquals(5, ScreenElementMatcher.parseElementIndex("element 5"))
        assertEquals(7, ScreenElementMatcher.parseElementIndex("အမှတ် ၇"))
        assertNull(ScreenElementMatcher.parseElementIndex("0"))
        assertNull(ScreenElementMatcher.parseElementIndex("settings"))
    }

    @Test
    fun validatesPointAndSwipeCoordinatesStrictly() {
        assertEquals(120f to 340f, ScreenElementMatcher.parsePointCoordinates("120, 340"))
        assertNull(ScreenElementMatcher.parsePointCoordinates("ambiguous"))
        assertNull(ScreenElementMatcher.parsePointCoordinates("-10, 50"))
        assertNull(ScreenElementMatcher.parsePointCoordinates("10, 20, 30"))

        val swipe = ScreenElementMatcher.parseSwipeCoordinates("100, 800, 100, 200")
        assertNotNull(swipe)
        assertEquals(4, swipe!!.size)
        assertNull(ScreenElementMatcher.parseSwipeCoordinates("100, 200"))
        assertNull(ScreenElementMatcher.parseSwipeCoordinates("ambiguous"))
    }
}
