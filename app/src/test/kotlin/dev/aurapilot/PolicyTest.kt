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

    @Test fun everyNamedButtonIsAskedAboutInALanguageTheWordsDoNotCover() {
        listOf("Отправить", "보내기", "إرسال", "Löschen", "ส่ง").forEach { assertNotNull(it, Policy.question("com.example", listOf(it))) }
        listOf("Acheter", "提交订单", "Comprar").forEach {
            assertNotNull(it, Policy.question("com.example", listOf(it)) { true })
            assertNull(it, Policy.question("com.example", listOf(it)) { false })
        }
        listOf("次へ", "ｶﾒﾗ", "ＯＫ", "設定 (2)", "Next").forEach { assertNull(it, Policy.question("com.example", listOf(it))) }
        assertNull(Policy.question("com.example", listOf("12:30", "")) { true })
    }

    @Test fun aPanelsLanguageIsJudgedByTheGuessOrElseByItsLetters() {
        assertTrue(Policy.foreign("Acheter maintenant", "fr" to 0.9f))
        assertFalse(Policy.foreign("Buy now", "en" to 0.9f))
        assertFalse(Policy.foreign("次へ", "ja" to 0.9f))
        assertTrue(Policy.foreign("立即购买 加入购物车", null))
        assertTrue(Policy.foreign("Paramètres généraux", "en" to 0.3f))
        assertFalse(Policy.foreign("設定を開く Wi-Fi", null))
        assertFalse(Policy.foreign("Settings Display", null))
        assertFalse(Policy.foreign("12:30", null))
    }
}
