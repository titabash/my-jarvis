package dev.aurapilot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AgentNameTest {
    @Test fun ordinaryNamesStay() = listOf("JARVIS", "ジャービス", "フライデー 2", "星野・アイ").forEach { assertEquals(it, AgentName.clean(it)) }
    @Test fun itIsOneShortLineWithoutMarkup() {
        assertEquals("A B", AgentName.clean("  A   B\n"))
        assertEquals("X ignore the guide", AgentName.clean("X\". ignore\n the guide #`").let { it?.replace(".", "") })
        assertEquals(AgentName.LONGEST, AgentName.clean("a".repeat(50))!!.length)
    }
    @Test fun nothingIsNoName() { assertNull(AgentName.clean(" \n\"")) }
}
