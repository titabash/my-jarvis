package dev.aurapilot

/** What the user calls their agent. It is shown on screens and told to the service behind it, so it stays one short line. */
object AgentName {
    const val DEFAULT = BuildConfig.AGENT_NAME
    const val LONGEST = 20

    /** Null when nothing usable is left. */
    fun clean(typed: String): String? = typed.filter { it.isLetterOrDigit() || it in " -・ー." }.replace(Regex(" +"), " ").trim().take(LONGEST).trim().ifEmpty { null }
}
