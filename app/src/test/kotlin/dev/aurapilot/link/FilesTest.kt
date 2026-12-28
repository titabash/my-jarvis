package dev.aurapilot.link

import org.junit.Assert.assertEquals
import org.junit.Test

class FilesTest {
    @Test fun aPathIsEscapedButForItsSlashes() {
        assertEquals("/fs/raw/workspace/a%20b/%E7%8C%AB.jpg", Files.rawPath("/workspace/a b/猫.jpg"))
        for (bad in listOf("", "/", "workspace/", "../secret", "a/../b", "a\nb")) org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { Files.rawPath(bad) }
    }
    @Test fun theBodyIsTheOneMetasGadgetsSend() {
        val bytes = byteArrayOf(-1, -40, 0, 13, 10)
        val text = Files.body("workspace/devices/aura-pilot/view.jpg", bytes).toString(Charsets.ISO_8859_1)
        val b = "--aura-pilot-7c1d9e52b0"
        assertEquals("$b\r\nContent-Disposition: form-data; name=\"path\"\r\n\r\nworkspace/devices/aura-pilot/view.jpg\r\n" +
            "$b\r\nContent-Disposition: form-data; name=\"overwrite\"\r\n\r\ntrue\r\n" +
            "$b\r\nContent-Disposition: form-data; name=\"file\"; filename=\"view.jpg\"\r\nContent-Type: image/jpeg\r\n\r\n" +
            bytes.toString(Charsets.ISO_8859_1) + "\r\n$b--\r\n", text)
    }
}
