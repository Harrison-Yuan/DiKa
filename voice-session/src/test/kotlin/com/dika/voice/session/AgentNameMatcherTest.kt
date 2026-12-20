package com.dika.voice.session
import com.dika.voice.session.AgentNameMatcher

import org.junit.Assert.assertEquals
import org.junit.Test

class AgentNameMatcherTest {
    @Test fun `strips leading name exact, case and yo insensitive`() {
        assertEquals("стой", AgentNameMatcher.stripLeadingName("Лео, стой", "Лео"))
        assertEquals("стоп", AgentNameMatcher.stripLeadingName("лёва стоп", "Лёва"))
        assertEquals("стоп", AgentNameMatcher.stripLeadingName("лева стоп", "Лёва"))
    }

    @Test fun `strips leading ASR near-misses within distance 1 for length ge 4`() {
        assertEquals("погоди", AgentNameMatcher.stripLeadingName("лева погоди", "Лёва"))
        assertEquals("погоди", AgentNameMatcher.stripLeadingName("лива погоди", "Лёва"))
        assertEquals("стой", AgentNameMatcher.stripLeadingName("тёма стой", "Тема"))
        assertEquals("стой", AgentNameMatcher.stripLeadingName("тима стой", "Тема"))
    }

    @Test fun `short names require exact token, longer words and mid-phrase names stay unchanged`() {
        assertEquals("леонид звонил", AgentNameMatcher.stripLeadingName("леонид звонил", "Лео"))
        assertEquals("леол звонил", AgentNameMatcher.stripLeadingName("леол звонил", "Лео")) // len 3 -> exact only
        assertEquals("открой окно", AgentNameMatcher.stripLeadingName("открой окно", "Лео"))
        assertEquals("эй лёва", AgentNameMatcher.stripLeadingName("эй лёва", "Лёва"))
    }

    @Test fun `blank name leaves transcript unchanged`() {
        assertEquals("лео стой", AgentNameMatcher.stripLeadingName("лео стой", ""))
    }

    @Test fun `strips leading name token with punctuation`() {
        assertEquals("открой окно", AgentNameMatcher.stripLeadingName("Лео, открой окно", "Лео"))
        assertEquals("открой окно", AgentNameMatcher.stripLeadingName("открой окно", "Лео"))
    }

    @Test fun `name-only utterance is returned unchanged`() {
        assertEquals("Лео", AgentNameMatcher.stripLeadingName("Лео", "Лео"))
    }

    // --- Round A: multilingual folding ---

    @Test fun `strips Turkish dotted and dotless I regardless of case`() {
        assertEquals("kapıyı aç", AgentNameMatcher.stripLeadingName("IŞIK kapıyı aç", "Işık"))
        assertEquals("kapıyı aç", AgentNameMatcher.stripLeadingName("ışık, kapıyı aç", "IŞIK"))
        assertEquals("kapıyı aç", AgentNameMatcher.stripLeadingName("Işık kapıyı aç", "IŞIK"))
    }

    @Test fun `strips Arabic name ignoring harakat`() {
        assertEquals("افتحي النافذة", AgentNameMatcher.stripLeadingName("سَارَة افتحي النافذة", "سارة"))
    }

    @Test fun `strips Uzbek name across apostrophe variants`() {
        assertEquals("oynani och", AgentNameMatcher.stripLeadingName("O'ktam, oynani och", "Oʻktam"))
    }

    @Test fun `chinese name is cut where the transcript has no spaces`() {
        // SenseVoice writes CJK punctuation, which folds into a word boundary.
        assertEquals("打开空调", AgentNameMatcher.stripLeadingName("小迪，打开空调", "小迪"))
        assertEquals("空调开到22度", AgentNameMatcher.stripLeadingName("小迪。空调开到22度", "小迪"))
        assertEquals("小迪", AgentNameMatcher.stripLeadingName("小迪", "小迪"))
        // Without any boundary there is nothing to cut on: the line goes to the agent whole
        // rather than guessing where the name ends.
        assertEquals("小迪打开空调", AgentNameMatcher.stripLeadingName("小迪打开空调", "小迪"))
    }
}
