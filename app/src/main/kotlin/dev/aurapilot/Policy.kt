package dev.aurapilot

/** What the Muse may do is up to the user, who allowed everything; this only decides what it has to ask about first. */
object Policy {
    // Notifications and system controls: shown only when asked for, so they are not sent along with every read.
    private val system = Regex("""android|.*\.systemui(\..*)?""")
    private val camera = Regex(""".*camera.*""", RegexOption.IGNORE_CASE)
    // These decide what apps, and the Muse itself, are allowed to do.
    private val grantsPower = Regex("""dev\.aurapilot|.*\.(permissioncontroller|packageinstaller)(\..*)?""")

    private val consequential = Regex(
        """送信|送る|投稿|公開|購入|注文|支払|決済|振込|送金|申し込|申込|予約を確定|確定する|削除|消去|退会|解約|同意|承認|""" +
            """\b(send|post|publish|share|buy|purchase|order|pay|checkout|transfer|subscribe|delete|remove|erase|agree|accept|approve|confirm)\b""",
        RegexOption.IGNORE_CASE)

    fun isSystem(pkg: String) = pkg.isEmpty() || system.matches(pkg)

    /** A picture of a camera panel would show the room. */
    fun mayPicture(pkg: String) = !isSystem(pkg) && !camera.matches(pkg)

    /** What to ask the user before pressing, or null. A word list misses some such buttons; the guide asks for care too. */
    fun question(pkg: String, texts: List<String>, foreign: () -> Boolean = { false }): String? {
        val button = texts.firstOrNull(consequential::containsMatchIn) ?: if (grantsPower.matches(pkg)) texts.firstOrNull() else null
        if (button == null) return texts.firstOrNull { text -> text.any(Char::isLetter) }?.takeIf { texts.any(::unfamiliar) || foreign() }
            ?.let { "Not pressed yet: \"${it.take(60)}\" is not in English or Japanese, so the app cannot tell whether it has lasting effects. Tell the user what it does; if they say yes, call again with confirmed true." }
        return button.let { "Not pressed yet: \"${it.take(60)}\" may have lasting effects. Ask the user out loud; if they say yes, call again with confirmed true." }
    }

    /** Has letters that neither English nor Japanese uses, so the word list above cannot know it. */
    fun unfamiliar(text: String) = text.any { it.isLetter() && !(it in 'a'..'z' || it in 'A'..'Z' || japanese(it)) }

    /**
     * Whether a panel showing [text] is in a language the word list does not cover. [guess] is the glasses' own guess of its
     * language and how sure it is; without a sure one the letters decide.
     */
    fun foreign(text: String, guess: Pair<String, Float>?): Boolean {
        if (guess != null && guess.second >= SURE) return guess.first !in READ
        val letters = text.filter(Char::isLetter)
        if (letters.isEmpty()) return false
        val kana = letters.count { it in 'ぁ'..'ヿ' || it in 'ｦ'..'ﾟ' }
        val han = letters.count { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HAN }
        return letters.count { unfamiliar(it.toString()) } * 100 > letters.length || han > 0 && kana == 0 && han * 2 > letters.length
    }

    private fun japanese(c: Char) = c in 'ａ'..'ｚ' || c in 'Ａ'..'Ｚ' || c in 'ｦ'..'ﾟ' || c == 'ー' || c == '々' || c == '〆' ||
        Character.UnicodeScript.of(c.code).let { it == Character.UnicodeScript.HAN || it == Character.UnicodeScript.HIRAGANA || it == Character.UnicodeScript.KATAKANA }
    private val READ = setOf("ja", "en")
    private const val SURE = 0.6f
}
