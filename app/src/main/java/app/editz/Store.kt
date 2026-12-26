package app.editz

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/** What a project folder holds besides its media. Undo steps are separate files that are never rewritten. */
@Serializable
data class Project(
    val id: String = newId(), val name: String, val modified: Long = System.currentTimeMillis(), val duration: Long = 0,
    val sources: List<Source> = emptyList(), val history: List<String> = emptyList(), val cursor: Int = 0,
)

class Store(private val root: File) {
    private val json = Json { ignoreUnknownKeys = true }

    fun folder(p: Project) = File(root, p.id)
    private fun step(p: Project, id: String) = File(folder(p), "edits/$id.json")

    fun create(name: String): Project {
        val p = Project(name = name)
        File(folder(p), "edits").mkdirs()
        File(folder(p), "cache").mkdirs()
        return push(p, Edit())
    }

    /** Projects, newest first, and how many folders couldn't be read. */
    fun list(): Pair<List<Project>, Int> {
        val folders = root.listFiles { f -> f.isDirectory }.orEmpty()
        val read = folders.mapNotNull { f -> runCatching { json.decodeFromString<Project>(File(f, "project.json").readText()) }.getOrNull() }
        return read.sortedByDescending { it.modified } to folders.size - read.size
    }

    fun write(p: Project): Project = p.also { File(folder(p), "project.json").writeBytesSafely(json.encodeToString(p).toByteArray()) }

    fun edit(p: Project): Edit = json.decodeFromString(step(p, p.history[p.cursor]).readText())

    /** Save a new undo step. The manifest changes only after the step is on disk, so a crash keeps the previous one. */
    fun push(p: Project, edit: Edit): Project {
        val id = newId()
        step(p, id).writeBytesSafely(json.encodeToString(edit).toByteArray())
        val history = (p.history.take(p.cursor + 1) + id).takeLast(200)
        val next = write(p.copy(history = history, cursor = history.size - 1, duration = edit.duration, modified = System.currentTimeMillis()))
        (p.history - history.toSet()).forEach { step(p, it).delete() }
        return next
    }

    fun move(p: Project, step: Int): Project = write(p.copy(cursor = (p.cursor + step).coerceIn(p.history.indices)))

    fun delete(p: Project) { folder(p).deleteRecursively() }
}
