package com.vsense.app

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class WakeFlowTest {
    private fun assets(name: String): File {
        val paths = listOf(File("src/main/assets/wake/$name"), File("app/src/main/assets/wake/$name"))
        return paths.first { it.exists() }
    }
    private fun tokenizer() = WakeTokenizer.fromLines(assets("vocab.tsv").readLines(Charsets.UTF_8))
    @Test fun tokenizerMatchesOfficialSentencePieceFixtures() {
        val t = tokenizer()
        assets("tokenizer-fixtures.tsv").readLines(Charsets.UTF_8).forEach {
            val p = it.split('\t'); assertEquals(p[0], p[1], t.encodePhrase(p[0]).joinToString(" "))
        }
    }
    @Test fun noKeywordMeansNoCommandWindow() {
        assertFalse(WakeFlow.commandWindow(10000, 0, false, false))
    }
    @Test fun keywordWindowExpires() {
        assertTrue(WakeFlow.commandWindow(1000, 12000, false, false))
        assertFalse(WakeFlow.commandWindow(12000, 12000, false, false))
        assertFalse(WakeFlow.commandWindow(20000, 12000, true, false))
    }
    @Test fun emergencyCancelRemainsAvailable() {
        assertTrue(WakeFlow.commandWindow(20000, 0, false, true))
    }
    @Test fun acknowledgementIsExplicit() {
        assertEquals("Yes, I'm listening.", WakeFlow.ACKNOWLEDGEMENT)
    }
    @Test fun customWakeNamesProduceRealModelTokens() {
        val kws = tokenizer().keywords("v-sense, rubix, hey jarvis")
        assertEquals(8, kws.lines().size)
        assertTrue(kws.lines().all { it.endsWith("@WAKE") })
        assertFalse(kws.contains("<unk>"))
    }
    @Test fun unsupportedOrUnboundedNamesAreRejected() {
        for (s in listOf("", "a".repeat(65), "नमस्ते", "hello @send")) {
            try { tokenizer().keywords(s); fail("Accepted unsupported keyword") } catch (_: IllegalArgumentException) {}
        }
    }
    @Test fun commandDeadlineCannotExtendBeyondWakeWindow() {
        assertEquals(10000L, WakeFlow.recognitionLimit(2000, 12000))
        assertEquals(1L, WakeFlow.recognitionLimit(13000, 12000))
        assertEquals(12000L, WakeFlow.recognitionLimit(1000, 21000))
        assertEquals(12000L, WakeFlow.recognitionLimit(1000, 0))
    }
    @Test fun quietCommandReturnsToKeywordsWithoutEighteenSecondWait() {
        assertFalse(WakeFlow.idleExpired(1000, 4499, false))
        assertTrue(WakeFlow.idleExpired(1000, 4500, false))
        assertFalse(WakeFlow.idleExpired(1000, 9000, true))
        assertFalse(WakeFlow.idleExpired(0, 9000, false))
    }
    @Test fun pronunciationAndRepeatedWakesDoNotBecomeActions() {
        val p = IntentParser("v-sense, rubix")
        for (s in listOf("vee sense", "v sense", "V-Sense", "vsense", "robix", "rubiks", "rubik's", "rubix rubix", "V sense, Robix!")) {
            assertTrue(s, p.hasWakeOnly(s))
            assertTrue(p.parse(s) is UnknownIntent)
        }
        assertFalse(p.hasWakeOnly("robix notify my guardian hello"))
        assertFalse(p.hasWakeOnly("ruby"))
        assertFalse(p.hasWakeOnly("we sense a change"))
        assertEquals("describe", p.stripWake("vee sense describe", true))
    }
    @Test fun aliasesAreScopedToConfiguredNamesAndBounded() {
        assertEquals(listOf("jarvis"), WakeAliases.expand(listOf("jarvis")))
        assertFalse(IntentParser("jarvis").hasWakeOnly("robix"))
        assertFalse(IntentParser("rubix").hasWakeOnly("rubix ".repeat(100)))
        val tokens = tokenizer().keywords("hey v-sense, v-sense, hey rubix, rubix")
        assertEquals(7, tokens.lines().size)
        assertTrue(tokens.lines().all { it.contains(":2.0 #0.20") })
    }
    @Test fun optionalHeyDoesNotCompeteWithAnAlreadyEnabledBasePhrase() {
        val t = tokenizer()
        assertEquals(t.keywords("v-sense, rubix"), t.keywords("hey v-sense, v-sense, hey rubix, rubix"))
        assertEquals(t.encodePhrase("hey jarvis").joinToString(" ") + " :2.0 #0.20 @WAKE", t.keywords("hey jarvis"))
        assertEquals(t.keywords("jarvis"), t.keywords("Hey Jarvis, JARVIS"))
    }
}
