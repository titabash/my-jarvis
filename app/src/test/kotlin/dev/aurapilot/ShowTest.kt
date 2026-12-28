package dev.aurapilot

import org.junit.Assert.assertEquals
import org.junit.Test

class ShowTest {
    @Test fun `a picture fills the space it has and keeps its shape`() {
        assertEquals(995 to 560, fitted(1_920, 1_080))
        assertEquals(315 to 560, fitted(1_080, 1_920))
        assertEquals(1_000 to 200, fitted(5_000, 1_000))
    }
    @Test fun `a small one is only doubled`() = assertEquals(200 to 100, fitted(100, 50))
}
