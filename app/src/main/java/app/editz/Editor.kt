@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class, androidx.media3.common.util.ExperimentalApi::class)

package app.editz

import android.app.Application
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import android.view.SurfaceView
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.transformer.Composition
import androidx.media3.transformer.CompositionPlayer
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class App(application: Application) : AndroidViewModel(application) {
    val store = Store(File(application.filesDir, "projects").apply { mkdirs() })
    var projects by mutableStateOf(store.list())
    var editor by mutableStateOf<Editor?>(null)

    fun open(p: Project) {
        editor = Editor(getApplication(), store, p, viewModelScope)
    }
    fun close() { editor?.close(); editor = null; projects = store.list() }
    override fun onCleared() { editor?.close() }
}

enum class Tool(val title: String) {
    Text("Text"), Image("Image"), Crop("Crop & rotate"), Shape("Canvas shape"), Color("Color"), Speed("Speed"),
    Placement("Placement"), Transition("Transition"), Pauses("Remove pauses"), Audio("Enhance audio"),
    Censor("Censor beep"), Volume("Volume & fades"), Move("Move")
}

/** Everything one open project needs. All of it runs on the main thread except the work inside `withContext`. */
class Editor(private val context: Context, private val store: Store, project: Project, parent: CoroutineScope) {
    private val scope = CoroutineScope(parent.coroutineContext + Job(parent.coroutineContext.job))
    var project by mutableStateOf(project); private set
    val folder: File = store.folder(project)
    private val cache = File(folder, "cache").apply { mkdirs() }
    val sources by derivedStateOf { this.project.sources.associateBy { it.id } }

    var saved by mutableStateOf(store.edit(project)); private set
    /** The unsaved result of an open tool or a drag. */
    var draft by mutableStateOf<Edit?>(null); private set
    val edit get() = draft ?: saved
    val size by derivedStateOf { edit.outputSize(sources) }

    var time by mutableLongStateOf(0L); private set
    var playing by mutableStateOf(false); private set
    var selection by mutableStateOf(emptySet<String>())
    /** The item that was tapped, which gets the trim handles. */
    var focus by mutableStateOf<String?>(null)
    var mark by mutableStateOf<Long?>(null)
    var range by mutableStateOf<LongRange?>(null)
    var clipboard by mutableStateOf<Clipboard?>(null)
    var snapping by mutableStateOf(true)
    var message by mutableStateOf<String?>(null)
    var busy by mutableStateOf<String?>(null); private set
    var exporting by mutableStateOf<Int?>(null); private set
    var exported by mutableStateOf<File?>(null)

    // ------------------------------------------------------------ changes

    fun commit(next: Edit) {
        draft = null
        if (next != saved) {
            try { project = store.push(project, next); saved = next }
            catch (e: IOException) { message = tr("The change couldn't be saved: %s", e.message) }
        }
        settle()
    }
    fun preview(next: Edit?) { draft = next; settle() }

    fun undo(step: Int) {
        if (tool != null || project.cursor + step !in project.history.indices) return
        try {
            val moved = project.copy(cursor = project.cursor + step)
            val edit = store.edit(moved)
            project = store.move(project, step); saved = edit
        } catch (e: Exception) { message = tr("That step can't be read: %s", e.message) }
        settle()
        denoiseMissing()
    }

    private fun settle() {
        val ids = edit.allIds
        if (!ids.containsAll(selection)) selection = selection.intersect(ids)
        if (focus !in ids) focus = null
        if (time > edit.duration) time = edit.duration
        refresh()
    }

    // ------------------------------------------------------------ selection

    fun select(id: String?, add: Boolean = false) {
        val group = if (id == null) emptySet() else edit.expand(setOf(id))
        val removing = id in selection
        selection = when { !add -> if (removing && focus == id) emptySet() else group; removing -> selection - group; else -> selection + group }
        focus = id.takeIf { it in selection }
    }

    /** The selection, or what lies under the playhead: the top picture with its sound. */
    fun targets(): Set<String> = selection.ifEmpty {
        val e = saved
        val at = min(time, max(0, e.duration - 1))
        val top = e.clips.filter { at in it }.maxByOrNull { it.layer }?.id ?: e.sounds.find { at in it }?.id
        if (top == null) emptySet() else e.expand(setOf(top))
    }

    private fun cutIds() = selection.ifEmpty { if (range != null) saved.allIds else emptySet() }

    fun copy() { clipboard = saved.copyItems(cutIds(), range).takeIf { it.length > 0 } }
    fun delete() {
        val (next, at) = saved.removeRange(cutIds(), range, time)
        range = null; selection = emptySet()
        time = at
        commit(next)
    }
    fun paste() {
        val (next, ids) = saved.paste(clipboard ?: return, time)
        commit(next); selection = ids; focus = null
    }
    fun split() {
        val (next, halves) = saved.split(time, selection.ifEmpty { saved.allIds })
        if (halves.isEmpty()) message = if (saved.transitionAt(time) != null) tr("Move out of the transition to split") else tr("Nothing to split here")
        else { commit(next); selection = emptySet(); focus = null }
    }
    fun markRange() {
        val a = mark
        range = null
        if (a == null) mark = time
        else { mark = null; if (time != a) range = min(a, time)..max(a, time) }
    }

    // ------------------------------------------------------------ tools

    var tool by mutableStateOf<Tool?>(null); private set
    var toolIds by mutableStateOf(emptySet<String>()); private set
    /** Where the open tool's title, image or beep sits on the timeline. */
    var toolRange by mutableStateOf(0L..0L)
    var overlayId by mutableStateOf<String?>(null); private set
    var join by mutableStateOf<Join?>(null); private set
    var pauses by mutableStateOf(emptyList<LongRange>())
    var moveScope by mutableStateOf(MoveScope.Selected)

    fun open(next: Tool, overlay: Overlay? = null) {
        pause()
        val ids = targets()
        val e = saved
        val problem = when (next) {
            Tool.Crop, Tool.Color, Tool.Placement -> if (e.clips.none { it.id in ids }) tr("Move the playhead over a video first") else null
            Tool.Volume, Tool.Audio, Tool.Censor -> if (e.sounds.none { it.id in ids }) tr("There is no sound here") else null
            Tool.Speed, Tool.Move -> if (ids.isEmpty()) tr("Select something first") else null
            Tool.Pauses -> if (e.sounds.isEmpty()) tr("There is no sound in this project") else null
            Tool.Text, Tool.Image -> if (overlay == null && e.clips.none { it.overlaps(time, time + FRAME) }) tr("Move the playhead over a video first") else null
            Tool.Transition -> if (e.joinAt(time, SECOND) == null) tr("Move the playhead to a cut first") else null
            Tool.Shape -> null
        }
        if (problem != null) { message = problem; return }
        toolIds = ids
        toolRange = overlay?.let { e.overlayRange(it.id) } ?: range ?: (time..min(e.duration, time + if (next == Tool.Censor) SECOND / 2 else 3 * SECOND))
        overlayId = overlay?.id
        join = if (next == Tool.Transition) e.joinAt(time, SECOND) else null
        pauses = emptyList()
        moveScope = MoveScope.Selected
        draft = e
        tool = next
        if (next == Tool.Text && overlay == null) putOverlay(Overlay(text = tr("Your text")))
        if (next == Tool.Transition && join?.transition == null) putTransition(Transition(left = join!!.left, right = join!!.right,
            style = if (join!!.left == null || join!!.right == null) Style.FadeColor else Style.Dissolve))
        // The middle of the cut shows the transition at work.
        if (next == Tool.Transition) edit.joinAt(time, SECOND)?.let { seek(it.time) }
    }
    fun cancelTool() { tool = null; preview(null) }
    fun applyTool() {
        var next = edit
        if (tool == Tool.Pauses) next = saved.removeRanges(pauses, pauseIds())
        tool = null; pauses = emptyList(); range = null
        commit(next)
        denoiseMissing()
    }

    val overlay get() = overlayId?.let(edit::overlay)
    fun putOverlay(value: Overlay?) {
        val id = overlayId ?: value?.id ?: return
        overlayId = id
        preview(edit.setOverlay(id, value, toolRange))
    }
    val transition get() = join?.let { j -> edit.transitions.find { it.left == j.left && it.right == j.right } }
    fun putTransition(value: Transition?) {
        val j = join ?: return
        // Always from the saved edit, so trying lengths never accumulates shifts.
        val next = saved.setTransition(j.left, j.right, value)
        if (value != null && next.transitions.none { it.left == j.left && it.right == j.right }) message = tr("These clips are too short for a transition")
        preview(next)
    }
    fun editClips(change: (Clip) -> Clip) = preview(edit.editClips(toolIds, change))
    fun editSounds(change: (Sound) -> Sound) = preview(edit.editSounds(toolIds, change))

    /** Selected speech, or every sound that belongs to a picture. */
    fun pauseSounds(): List<Sound> {
        val linked = saved.links.flatten().toSet()
        return saved.sounds.filter { if (selection.isEmpty()) it.id in linked else it.id in selection }.ifEmpty { saved.sounds }
    }
    private fun pauseIds() = saved.expand(pauseSounds().mapTo(HashSet()) { it.id })

    fun toggleBookmark() {
        val near = saved.bookmarks.filter { b -> saved.timeOf(b)?.let { kotlin.math.abs(it - time) <= FRAME } == true }
        commit(if (near.isEmpty()) saved.addBookmark(time) else saved.copy(bookmarks = saved.bookmarks - near.toSet()))
    }

    // ------------------------------------------------------------ media

    /** Copy media into the project, then let [place] put it on the timeline. */
    fun import(uris: List<Uri>, place: (Edit, List<Source>) -> Edit) {
        if (uris.isEmpty()) return
        scope.launch {
            busy = tr("Importing…")
            val added = ArrayList<Source>()
            val failed = ArrayList<String>()
            for (uri in uris) try { added += withContext(Dispatchers.IO) { importMedia(context, uri, folder) } }
                catch (e: Exception) { if (!isActive) throw e; Log.w("Editz", "Import failed", e); failed += e.message ?: tr("A file couldn't be imported") }
            busy = null
            if (failed.isNotEmpty()) message = failed.joinToString("\n")
            if (added.isEmpty()) return@launch
            project = project.copy(sources = project.sources + added)
            commit(place(saved, added))
            loadWaves()
        }
    }
    fun addClips(uris: List<Uri>, at: Long) = import(uris) { e, s -> e.paste(clipsFor(s), at).first }
    fun addSound(uri: Uri) = import(listOf(uri)) { e, s ->
        if (!s[0].hasAudio) { message = tr("%s has no sound", s[0].name); e }
        else e.copy(sounds = e.sounds + Sound(source = s[0].id, start = time, length = s[0].duration))
    }
    /** Picture in picture. It stays unlinked, so trimming it never moves the footage below. */
    fun addOnTop(uri: Uri) = import(listOf(uri)) { e, s ->
        val clip = Clip(source = s[0].id, start = time, length = s[0].duration, layer = (e.clips.maxOfOrNull { it.layer } ?: 0) + 1, placement = Placement(.74f, .26f, .4f, .4f))
        e.copy(clips = e.clips + clip, sounds = e.sounds + if (s[0].hasAudio) listOf(Sound(source = s[0].id, start = time, length = s[0].duration)) else emptyList())
    }
    fun addImage(uri: Uri) {
        scope.launch {
            try {
                val source = withContext(Dispatchers.IO) { importMedia(context, uri, folder) }
                open(Tool.Image)
                if (tool == Tool.Image) putOverlay(Overlay(image = source.file, y = .5f, size = .4f))
            } catch (e: IOException) { message = e.message }
        }
    }
    fun addLut(uri: Uri) {
        scope.launch {
            try {
                val name = "${newId()}.cube"
                withContext(Dispatchers.IO) {
                    val file = File(folder, name)
                    try {
                        (context.contentResolver.openInputStream(uri) ?: throw IOException(tr("Can't open the LUT"))).use { i -> file.outputStream().use { i.copyTo(it) } }
                        readCube(file)
                    } catch (e: Exception) { file.delete(); throw e }
                }
                if (tool == Tool.Color) editClips { it.copy(grade = (it.grade ?: Grade()).copy(lut = name)) }
            } catch (e: IOException) { message = e.message }
        }
    }

    val waves = mutableStateMapOf<String, Waveform>()
    private var waveJob: Job? = null
    private fun loadWaves() {
        if (waveJob?.isActive == true) return
        waveJob = scope.launch {
            while (true) {
                val next = sources.values.find { it.hasAudio && it.id !in waves } ?: break
                waves[next.id] = try { withContext(Dispatchers.IO) { Waveform.load(File(folder, next.file), cache) } }
                    catch (e: Exception) { if (!isActive) throw e; Waveform(FloatArray(0), FloatArray(0)) }
            }
        }
    }

    val thumbnails = Thumbnails(folder)
    var thumbnailTick by mutableIntStateOf(0); private set
    private val wanted = LinkedHashMap<String, Pair<Source, Long>>()
    private val missing = HashSet<String>()
    private var thumbnailJob: Job? = null
    /** Ask for the frames now on screen. Older requests that scrolled away are dropped. */
    fun requestThumbnails(list: List<Pair<Source, Long>>) {
        wanted.clear()
        for (w in list) thumbnails.key(w.first, w.second).let { if (it !in missing) wanted[it] = w }
        if (wanted.isEmpty() || thumbnailJob?.isActive == true) return
        thumbnailJob = scope.launch {
            while (wanted.isNotEmpty()) {
                val (key, w) = wanted.entries.first()
                wanted.remove(key)
                if (withContext(Dispatchers.IO) { thumbnails.load(w.first, w.second) } == null) missing += key
                thumbnailTick++
            }
        }
    }

    private fun missingDenoise(e: Edit) = e.sounds.mapNotNull { s -> s.denoiseAmount()?.let { sources.getValue(s.source) to it } }.distinct()
        .filter { (s, amount) -> !denoisedFile(s, amount, cache).exists() }
    private var denoiseJob: Job? = null
    private fun denoiseMissing() {
        if (denoiseJob?.isActive == true || missingDenoise(saved).isEmpty()) return
        denoiseJob = scope.launch { if (prepareDenoise()) rebuild() }
    }
    private suspend fun prepareDenoise(): Boolean {
        val job = kotlin.coroutines.coroutineContext.job
        busy = tr("Reducing noise…")
        try {
            while (true) {
                val (source, amount) = missingDenoise(saved).firstOrNull() ?: return true
                withContext(Dispatchers.Default) { denoise(File(folder, source.file), denoisedFile(source, amount, cache), amount) { !job.isActive } }
            }
        } catch (e: IOException) { message = tr("Noise reduction failed: %s", e.message); return false }
        finally { busy = null }
    }

    // ------------------------------------------------------------ player

    private var player: CompositionPlayer? = null
    private var live: Live? = null
    private var built: Any? = null
    private var view: SurfaceView? = null
    private var active = true
    private var rebuildJob: Job? = null
    private var seekJob: Job? = null
    private var seekTo: Long? = null

    fun attach(surface: SurfaceView?) { view = surface; if (surface == null) releasePlayer() else rebuild() }
    fun setActive(value: Boolean) { active = value; if (value) rebuild() else { pause(); releasePlayer() } }

    private fun releasePlayer() { rebuildJob?.cancel(); player.let { player = null; it?.release() }; built = null; playing = false }

    private fun rebuild() {
        val resume = playing
        releasePlayer()
        val e = edit
        if (!active || view == null || exporting != null || e.items.isEmpty()) return
        val scale = min(1f, 1280f / max(size.width, size.height))
        val small = Canvas((size.width * scale / 2).roundToInt() * 2, (size.height * scale / 2).roundToInt() * 2)
        live = Live(e, folder, sources)
        built = e.structure()
        val fresh = previewPlayer(context)
        player = fresh.apply {
            addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    // A slow release reports itself here, but that player is already replaced.
                    if (player !== fresh) return
                    playing = false; message = tr("The preview stopped: %s", error.cause?.message ?: error.message)
                }
                override fun onPlaybackStateChanged(state: Int) { if (player === fresh && state == Player.STATE_ENDED && playing) { pause(); time = edit.duration } }
                override fun onPlayWhenReadyChanged(ready: Boolean, reason: Int) { if (player === fresh) playing = ready }
            })
            setVideoSurfaceView(view)
            setComposition(compose(context, live!!, small), previewMs(time))
            playWhenReady = resume
            prepare()
        }
        playing = resume
    }

    private fun previewMs(t: Long) = min(t, edit.duration - FRAME).coerceAtLeast(0) / 1000

    private fun refresh() {
        val e = edit
        if (built != null && built == e.structure()) { live?.edit = e; if (!playing) show(time) }
        else { rebuildJob?.cancel(); rebuildJob = scope.launch { delay(120); rebuildJob = null; rebuild() } }
    }

    /** Seek the picture. Each frame gets a chance to appear before the next request, or a fast drag would show nothing. */
    private fun show(t: Long) {
        seekTo = t
        if (seekJob?.isActive == true) return
        seekJob = scope.launch {
            while (true) {
                val at = previewMs(seekTo ?: break)
                seekTo = null
                val p = player ?: break
                if (p.currentPosition == at) p.redraw() else p.seekTo(at)
                var waited = 0
                do { delay(15); waited += 15 } while (player === p && p.playbackState == Player.STATE_BUFFERING && waited < 400)
            }
        }
    }

    fun seek(t: Long) { pause(); time = t.coerceIn(0, edit.duration); show(time) }
    fun pause() { if (playing) { player?.pause(); playing = false } }
    fun playPause() {
        val p = player ?: return
        if (playing) { pause(); return }
        if (time >= edit.duration - FRAME) time = 0
        seekTo = null
        p.seekTo(previewMs(time)); p.play()
    }
    fun tick() { player?.let { if (playing && it.playbackState == Player.STATE_READY) time = (it.currentPosition * 1000).coerceIn(0, edit.duration) } }

    /** Step to the previous or next of [points]. */
    fun jump(points: List<Long>, forward: Boolean) {
        val to = if (forward) points.filter { it > time + 1000 }.minOrNull() else points.filter { it < time - 1000 }.maxOrNull()
        if (to != null) seek(to)
    }

    // ------------------------------------------------------------ export

    private var exportJob: Job? = null

    /** [shortSide] null keeps the project's own size. */
    fun export(shortSide: Int?, hevc: Boolean) {
        if (exporting != null || saved.items.isEmpty()) return
        pause()
        exportJob = scope.launch {
            var transformer: Transformer? = null
            val dir = File(folder, "exports").apply { deleteRecursively(); mkdirs() }
            val out = File(dir, project.name.replace(Regex("[^\\p{L}\\p{N} _-]"), "_").take(60).ifBlank { tr("Video") } + ".mp4")
            var finished = false
            exporting = 0
            releasePlayer()
            try {
                if (!prepareDenoise()) return@launch
                val full = saved.outputSize(sources)
                val scale = if (shortSide == null) 1f else min(1f, shortSide / min(full.width, full.height).toFloat())
                val size = Canvas((full.width * scale / 2).roundToInt() * 2, (full.height * scale / 2).roundToInt() * 2)
                var failure: ExportException? = null
                transformer = Transformer.Builder(context).setVideoMimeType(if (hevc) MimeTypes.VIDEO_H265 else MimeTypes.VIDEO_H264).setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, result: ExportResult) { finished = true }
                        override fun onError(composition: Composition, result: ExportResult, exception: ExportException) { failure = exception }
                    }).build()
                transformer.start(compose(context, Live(saved, folder, sources), size), out.path)
                val holder = ProgressHolder()
                while (!finished && failure == null) {
                    if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) exporting = holder.progress
                    delay(100)
                }
                failure?.let { message = tr("The export failed: %s", "${it.cause?.message ?: it.message} (${it.errorCodeName})") }
            } finally {
                if (!finished) { transformer?.cancel(); out.delete() }
                exporting = null
                if (finished) exported = out
                rebuild()
            }
        }
    }
    fun cancelExport() { exportJob?.cancel() }

    fun saveToGallery(file: File) {
        scope.launch {
            message = try {
                withContext(Dispatchers.IO) {
                    val resolver = context.contentResolver
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, file.name); put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                        if (Build.VERSION.SDK_INT >= 29) { put(MediaStore.MediaColumns.RELATIVE_PATH, "Movies/Editz"); put(MediaStore.MediaColumns.IS_PENDING, 1) }
                    }
                    val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: throw IOException(tr("The gallery refused the file"))
                    try {
                        (resolver.openOutputStream(uri) ?: throw IOException(tr("The gallery refused the file"))).use { o -> file.inputStream().use { it.copyTo(o) } }
                        if (Build.VERSION.SDK_INT >= 29) resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                    } catch (e: Exception) { resolver.delete(uri, null, null); throw e }
                }
                tr("Saved to Movies/Editz")
            } catch (e: IOException) { tr("It couldn't be saved: %s", e.message) } catch (e: SecurityException) { tr("It couldn't be saved: %s", e.message) }
        }
    }

    fun close() {
        scope.coroutineContext.job.cancelChildren()
        scope.coroutineContext.job.cancel()
        releasePlayer()
        // A thumbnail may still be decoding, and it holds the same lock.
        Thread { thumbnails.release() }.start()
    }

    init { loadWaves(); denoiseMissing() }
}
