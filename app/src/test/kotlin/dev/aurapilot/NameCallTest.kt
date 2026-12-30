package dev.aurapilot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NameCallTest {
    private val names = NameCall.spellings("JARVIS", emptyList())
    private fun after(vararg heard: String) = NameCall.after(heard.toList(), names)

    @Test fun theNameIsFoundHoweverItIsWritten() {
        for (text in listOf("ジャービス、ストップ", "Jarvis ストップ", "ＪＡＲＶＩＳストップ", "ねえジャーヴィス ストップ", "ジャビスストップ", "じゃーびすストップ"))
            assertTrue(text, NameCall.isStop(after(text)!!))
        assertEquals("", after("ジャービス"))
        assertTrue("one letter off", after("ジャーミス、次へ") != null)
        assertTrue("the second guess has it", after("サービス ストップ", "ジャービス ストップ") != null)
    }

    @Test fun otherTalkIsNotACall() {
        for (text in listOf("このサービスは便利です", "ストップ", "ジャズを聞こう", "今日の会議は三時からです", "")) assertEquals(text, null, after(text))
    }

    @Test fun anotherNameIsFoundAsItWasHeardWhenRegistered() {
        assertEquals(null, NameCall.after(listOf("フライデー 開いて"), NameCall.spellings("FRIDAY", emptyList())))
        assertEquals("開いて", NameCall.after(listOf("フライデー 開いて"), NameCall.spellings("FRIDAY", listOf("フライデー"))))
    }

    @Test fun onlyAPlainStopIsAStop() {
        assertTrue(NameCall.isStop(after("ジャービス、ストップ、ストップ")!!))
        assertTrue(NameCall.isStop(after("ジャービス止めてください")!!))
        assertFalse(NameCall.isStop(after("ジャービス、音楽を止めて")!!))
        assertFalse(NameCall.isStop(after("ジャービス、止めて次へ")!!))
        assertFalse(NameCall.isStop(after("ジャービス、やめて代わりにYouTubeを開いて")!!))
    }
}
