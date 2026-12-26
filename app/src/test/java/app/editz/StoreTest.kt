package app.editz

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class StoreTest {
    @get:Rule val temp = TemporaryFolder()
    private fun edit(n: Int) = Edit(clips = listOf(Clip(id = "c", source = "s", start = 0, length = n * SECOND, grade = Grade(look = Look.Ink))))

    @Test fun undoSurvivesReopeningAndANewEditDropsRedo() {
        val store = Store(temp.root)
        var p = store.create("Trip")
        for (n in 1..3) p = store.push(p, edit(n))
        store.move(p, -2)
        p = Store(temp.root).list().first.single()
        assertEquals(edit(1), store.edit(p)); assertEquals(edit(3), store.edit(store.move(p, 2)))
        p = store.push(p, edit(9))
        assertEquals(edit(9), store.edit(store.move(p, 5)))
        assertEquals("no step files are left behind", p.history.size, File(store.folder(p), "edits").list()!!.size)
    }

    @Test fun aDamagedProjectIsReportedAndDoesNotHideOthers() {
        val store = Store(temp.root)
        store.create("Good")
        File(store.folder(store.create("Bad")), "project.json").writeText("{")
        val (projects, unreadable) = store.list()
        assertEquals(listOf("Good"), projects.map { it.name }); assertEquals(1, unreadable)
    }
}
