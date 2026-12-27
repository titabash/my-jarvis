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
    fun question(pkg: String, texts: List<String>): String? {
        val button = texts.firstOrNull(consequential::containsMatchIn) ?: if (grantsPower.matches(pkg)) texts.firstOrNull() else null
        return button?.let { "Not pressed yet: \"${it.take(60)}\" may have lasting effects. Ask the user out loud; if they say yes, call again with confirmed true." }
    }
}
