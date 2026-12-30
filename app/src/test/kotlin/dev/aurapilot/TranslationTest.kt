package dev.aurapilot

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslationTest {
    private val main = File("src/main")
    private fun strings(folder: String) = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(main, "res/$folder/strings.xml"))
        .getElementsByTagName("string").let { all -> (0 until all.length).associate { all.item(it).attributes.getNamedItem("name").nodeValue to all.item(it).textContent } }
    private val english = strings("values")
    private val others = File(main, "res").list()!!.filter { Regex("values-[a-z]{2}.*").matches(it) && File(main, "res/$it/strings.xml").exists() }

    @Test fun everyLanguageHasTheSameTextsWithTheSameGaps() {
        assertTrue("values-ja" in others)
        val gap = Regex("%\\d+\\$[sd]")
        for (folder in others) {
            val texts = strings(folder)
            assertEquals(folder, english.keys, texts.keys)
            for ((key, text) in texts) assertEquals("$folder $key", gap.findAll(english.getValue(key)).map { it.value }.toSortedSet(), gap.findAll(text).map { it.value }.toSortedSet())
        }
    }

    @Test fun englishIsEnglish() = english.forEach { (key, text) -> assertTrue("$key: $text", japanese.none(text::contains)) }

    /** Texts belong in res/values. What is left here are words looked for on the screen or in speech. */
    @Test fun noTextForTheUserIsInTheCode() {
        val words = setOf("NameCall.kt", "Policy.kt")
        val found = File(main, "kotlin").walk().filter { it.extension == "kt" && it.name !in words }.flatMap { file ->
            file.readLines().mapIndexedNotNull { i, line ->
                val literals = Regex("\"([^\"\\\\]|\\\\.)*\"").findAll(line).map { it.value }.toList()
                "${file.name}:${i + 1}: ${line.trim()}".takeIf { literals.any { text -> letters.containsMatchIn(text) } && MATCHED.none(line::contains) }
            }
        }.toList()
        assertEquals("move these to res/values", emptyList<String>(), found)
    }

    private val japanese = ('ぁ'..'ヿ').map(Char::toString)
    private val letters = Regex("[ぁ-ヿ一-龠]")
    private companion object {
        val MATCHED = listOf("val RECENTER", "val ALL_APPS", "val ENVIRONMENT", "val TIDY_UP", "val SHADE_TITLES", "info.actionList.firstOrNull", "removeSuffix(", "text[it] in", "typed.filter")
    }
}
