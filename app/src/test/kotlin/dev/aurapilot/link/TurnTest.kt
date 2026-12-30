package dev.aurapilot.link

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnTest {
    private fun event(name: String, payload: JSONObject) = JSONObject().put("type", "event").put("event", name).put("payload", payload)

    /** Meta's own cases for what a reply says. */
    @Test fun repliesReadAsMetaSpecifies() {
        val cases = JSONObject(javaClass.getResource("/reply_text_v1.json")!!.readText()).getJSONArray("cases")
        assertTrue(cases.length() > 10)
        for (i in 0 until cases.length()) {
            val case = cases.getJSONObject(i)
            val turn = Turn("note", null, 0)
            val events = case.getJSONArray("events")
            for (j in 0 until events.length()) events.getJSONObject(j).let { turn.feed(event(it.getString("event"), it.getJSONObject("payload")), 0) }
            val expected = case.getJSONArray("replies").let { r -> (0 until r.length()).map(r::getString) }
            assertEquals(case.getString("name"), expected, turn.replies.map { it.text })
            assertTrue(case.getString("name"), turn.replies.all { it.done })
        }
    }

    @Test fun wordsAddedWhileItWorksKeepTheTurnOpenUntilAnswered() {
        val turn = Turn("note", null, 0)
        turn.feed(event("message.assistant", JSONObject().put("message_id", "a").put("reply_to_message_id", "note").put("display_text", "開きます")), 0)
        turn.join("stop", 1_000)
        assertFalse(turn.complete(10_000, 0))
        turn.feed(event("message.assistant", JSONObject().put("message_id", "b").put("reply_to_message_id", "stop").put("display_text", "止めました")), 11_000)
        assertEquals(listOf("開きます", "止めました"), turn.replies.map { it.text })
        assertTrue(turn.complete(15_000, 0))
    }

    @Test fun addedWordsAnsweredTogetherWithTheRestDoNotHoldForever() {
        val turn = Turn("note", null, 0)
        turn.join("more", 0)
        turn.feed(event("message.assistant", JSONObject().put("message_id", "a").put("reply_to_message_id", "note").put("display_text", "はい")), 1_000)
        assertFalse(turn.complete(20_000, 0))
        assertTrue(turn.complete(31_500, 0))
    }

    @Test fun waitsWhileTheMuseWorks() {
        val turn = Turn("note", null, 0)
        turn.feed(event("task.status", JSONObject().put("status", "running").put("reply_to_message_id", "note")), 0)
        turn.feed(event("message.assistant", JSONObject().put("message_id", "a").put("reply_to_message_id", "note").put("display_text", "開きます")), 0)
        assertFalse(turn.complete(100_000, 0))
        turn.feed(event("task.status", JSONObject().put("status", "completed").put("reply_to_message_id", "other")), 0)
        assertFalse("another request's status", turn.complete(100_000, 0))
        turn.feed(event("task.status", JSONObject().put("status", "completed").put("reply_to_message_id", "note")), 1_000)
        assertFalse("still operating", turn.complete(3_000, 2_900))
        assertTrue(turn.complete(5_000, 2_900))
    }
}
