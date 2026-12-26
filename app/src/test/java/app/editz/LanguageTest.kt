package app.editz

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class LanguageTest {
    /** Every key used in the code, plus titles that are translated where they are shown. */
    private fun keys(): Set<String> {
        val code = File("src/main/java/app/editz").listFiles()!!.filter { it.name != "Language.kt" }.joinToString("\n") { it.readText() }
        val direct = Regex("""\btr\("((?:[^"\\]|\\.)*)"""").findAll(code).map { it.groupValues[1].replace("\\n", "\n") }
        val titles = Look.entries.map { it.title } + Font.entries.map { it.title } + FilterKind.entries.map { it.title } + Style.entries.map { it.title } +
            MoveScope.entries.map { it.title } + Tool.entries.map { it.title } + Wave.entries.map { it.name }
        return direct.toSet() + titles
    }

    @Test fun italianIsTheDefaultAndCoversEverything() {
        assertEquals("Annulla", tr("Cancel"))
        assertTrue("the scan found the code", keys().size > 150)
        assertEquals(emptySet<String>(), keys() - italian.keys)
    }

    @Test fun translationsTakeTheSameArguments() {
        val argument = Regex("%(?:\\.\\d)?[sdf%]")
        for ((english, local) in italian) assertEquals(english, argument.findAll(english).map { it.value }.toList(), argument.findAll(local).map { it.value }.toList())
    }
}
