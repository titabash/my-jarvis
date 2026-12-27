package dev.aurapilot

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PolicyTest {
    @Test fun buttonsWithConsequencesAreAskedAbout() {
        listOf("送信", "今すぐ購入", "削除", "Send message", "PAY NOW", "同意して続ける")
            .forEach { assertNotNull(it, Policy.question("com.example", listOf("", it))) }
        listOf("次へ", "検索", "Postcards", "Display", "").forEach { assertNull(it, Policy.question("com.example", listOf(it))) }
    }

    @Test fun settingsAreFreeButGrantingPermissionsIsAskedAbout() {
        assertNull(Policy.question("com.android.settings", listOf("Wi-Fi")))
        listOf("com.google.android.permissioncontroller", "com.google.android.packageinstaller", "dev.aurapilot")
            .forEach { assertNotNull(it, Policy.question(it, listOf("OK"))) }
    }

    @Test fun systemPanelsAreSeparateAndTheRoomIsNotPictured() {
        listOf("com.android.systemui", "android", "").forEach { assertTrue(it, Policy.isSystem(it)); assertFalse(it, Policy.mayPicture(it)) }
        assertFalse(Policy.mayPicture("com.google.android.apps.vr.camera"))
        assertTrue(Policy.mayPicture("com.android.settings"))
    }
}
