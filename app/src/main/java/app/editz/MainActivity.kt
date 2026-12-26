package app.editz

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.SurfaceView
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.automirrored.outlined.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date
import kotlin.math.max
import kotlin.math.min

private val Accent = Color(0xFFFF404A)
private val Panel = Color(0xFF1C1C1E)

class MainActivity : ComponentActivity() {
    private val app by viewModels<App>()

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        loadLanguage(this) // Android has just put back the phone's own number format.
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        loadLanguage(this)
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))
        // Android may have ended the process while a project was open.
        savedInstanceState?.getString("project")?.let { id -> if (app.editor == null) app.projects.first.find { it.id == id }?.let(::open) }
        setContent {
            MaterialTheme(darkColorScheme(primary = Accent, onPrimary = Color.White, secondaryContainer = Color(0xFF5A1D22), background = Color.Black, surface = Color.Black, surfaceContainerHigh = Panel, surfaceContainerLow = Panel)) {
                Surface(Modifier.fillMaxSize()) {
                    val editor = app.editor
                    if (editor == null) Projects(app, ::open) else key(editor) { EditorScreen(editor, app::close) }
                }
            }
        }
    }

    private fun open(p: Project) {
        try { app.open(p) } catch (e: Exception) { android.widget.Toast.makeText(this, tr("This project can't be opened: %s", e.message), android.widget.Toast.LENGTH_LONG).show() }
    }
    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); outState.putString("project", app.editor?.project?.id) }
    override fun onStart() { super.onStart(); app.editor?.setActive(true) }
    override fun onStop() { super.onStop(); app.editor?.setActive(false) }
}

// ---------------------------------------------------------------- projects

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Projects(app: App, open: (Project) -> Unit) {
    var renaming by remember { mutableStateOf<Project?>(null) }
    var deleting by remember { mutableStateOf<Project?>(null) }
    var settings by remember { mutableStateOf(false) }
    val (projects, unreadable) = app.projects
    Scaffold(
        topBar = { TopAppBar({ Text("Editz") }, actions = { IconButton({ settings = true }) { Icon(Icons.Outlined.Settings, tr("Settings")) } }) },
        floatingActionButton = {
            ExtendedFloatingActionButton({ open(app.store.create(tr("Project %s", DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date())))) }, containerColor = Accent, contentColor = Color.White) {
                Icon(Icons.Filled.Add, null); Text(tr("New project"), Modifier.padding(start = 8.dp))
            }
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp, padding.calculateTopPadding(), 12.dp, padding.calculateBottomPadding() + 90.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (unreadable > 0) item { Text(tr("Projects that couldn't be read: %d. The files are still on the device.", unreadable), color = Orange) }
            if (projects.isEmpty()) item { Text(tr("No projects yet. Create one, then add videos and photos from your gallery."), Modifier.padding(vertical = 40.dp), color = Color.Gray) }
            items(projects, key = { it.id }) { p ->
                var menu by remember { mutableStateOf(false) }
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Panel).clickable { open(p) }.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    val cover by produceState<android.graphics.Bitmap?>(null, p) {
                        value = p.sources.find { it.kind != Kind.AUDIO }?.let { s -> withContext(Dispatchers.IO) { Thumbnails(app.store.folder(p)).run { load(s, 0).also { release() } } } }
                    }
                    Box(Modifier.size(84.dp, 56.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xFF333333))) { cover?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) } }
                    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                        Text(p.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${clock(p.duration)} · ${DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(p.modified))}", color = Color.Gray, fontSize = 13.sp)
                    }
                    Box {
                        IconButton({ menu = true }) { Icon(Icons.Filled.MoreVert, tr("Options for %s", p.name)) }
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem({ Text(tr("Rename")) }, { menu = false; renaming = p })
                            DropdownMenuItem({ Text(tr("Delete")) }, { menu = false; deleting = p })
                        }
                    }
                }
            }
        }
    }
    if (settings) Settings { settings = false }
    renaming?.let { p ->
        var name by remember(p) { mutableStateOf(p.name) }
        AlertDialog({ renaming = null }, title = { Text(tr("Rename project")) }, text = { OutlinedTextField(name, { name = it }, singleLine = true) },
            confirmButton = { TextButton({ app.store.write(p.copy(name = name.trim())); app.projects = app.store.list(); renaming = null }, enabled = name.isNotBlank()) { Text(tr("Rename")) } },
            dismissButton = { TextButton({ renaming = null }) { Text(tr("Cancel")) } })
    }
    deleting?.let { p ->
        AlertDialog({ deleting = null }, title = { Text(tr("Delete “%s”?", p.name)) }, text = { Text(tr("Its copies of your media go with it. The originals in your gallery stay. This can't be undone.")) },
            confirmButton = { TextButton({ app.store.delete(p); app.projects = app.store.list(); deleting = null }) { Text(tr("Delete")) } },
            dismissButton = { TextButton({ deleting = null }) { Text(tr("Cancel")) } })
    }
}

@Composable
private fun Settings(onClose: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(onClose, title = { Text(tr("Settings")) }, text = {
        Column(Modifier.selectableGroup()) {
            Text(tr("Language"), color = Accent, style = MaterialTheme.typography.labelLarge)
            for (l in Language.entries) Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(l == language, role = Role.RadioButton) { switchLanguage(context, l) }, verticalAlignment = Alignment.CenterVertically) {
                RadioButton(l == language, null)
                Text(l.title, Modifier.padding(start = 12.dp))
            }
        }
    }, confirmButton = { TextButton(onClose) { Text(tr("Close")) } })
}

// ---------------------------------------------------------------- editor

private val visual = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditorScreen(editor: Editor, onClose: () -> Unit) {
    var sheet by remember { mutableStateOf(false) }
    var exportSheet by remember { mutableStateOf(false) }
    var addAt by remember { mutableLongStateOf(0) }
    val add = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { editor.addClips(it, addAt) }
    val top = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { it?.let(editor::addOnTop) }
    val image = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { it?.let(editor::addImage) }
    val sound = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(editor::addSound) }
    val addClips = { at: Long -> addAt = at; add.launch(visual) }

    BackHandler { when { editor.exporting != null -> editor.cancelExport(); editor.tool != null -> editor.cancelTool(); editor.selection.isNotEmpty() -> editor.select(null); else -> onClose() } }
    LaunchedEffect(editor.playing) { while (editor.playing) { withFrameNanos { }; editor.tick() } }
    val window = (LocalContext.current as ComponentActivity).window
    val awake = editor.playing || editor.exporting != null
    DisposableEffect(awake) {
        if (awake) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }

    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
        val wide = maxWidth > maxHeight
        val timeline = @Composable { m: Modifier -> if (editor.edit.items.isEmpty()) EmptyTimeline { addClips(0) } else Timeline(editor, m, addClips) }
        val controls = @Composable { m: Modifier ->
            val tool = editor.tool
            if (tool != null) ToolPanel(editor, tool, m)
            else Column(m.padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { Transport(editor); Buttons(editor, { sheet = true }) { exportSheet = true } }
        }
        if (wide) Column(Modifier.fillMaxSize()) {
            Row(Modifier.weight(1f)) {
                Preview(editor, onClose, Modifier.weight(1f).fillMaxHeight())
                Box(Modifier.weight(1f).fillMaxHeight()) { controls(Modifier.fillMaxWidth()) }
            }
            timeline(Modifier)
            if (editor.tool == null) Actions(editor)
        } else Column(Modifier.fillMaxSize()) {
            Preview(editor, onClose, Modifier.weight(1f).fillMaxWidth())
            if (editor.tool == null) { controls(Modifier); timeline(Modifier.padding(top = 8.dp)); Actions(editor) }
            else { timeline(Modifier); controls(Modifier.heightIn(max = this@BoxWithConstraints.maxHeight * .42f)) }
        }
        editor.busy?.let { Wait(it, null, null) }
        editor.exporting?.let { Wait(tr("Exporting… %d%%\nKeep Editz open until it finishes.", it), it / 100f, editor::cancelExport) }
    }

    if (sheet) ModalBottomSheet({ sheet = false }, containerColor = Panel) {
        fun close(action: () -> Unit) = { sheet = false; action() }
        val entries: List<Triple<ImageVector, String, () -> Unit>> = listOf(
            Triple(Icons.Outlined.VideoLibrary, tr("Add video or photo")) { addClips(editor.time) },
            Triple(Icons.Outlined.PictureInPicture, tr("Video on top")) { top.launch(visual) },
            Triple(Icons.Outlined.LibraryMusic, tr("Add audio")) { sound.launch(arrayOf("audio/*", "application/ogg")) },
            Triple(Icons.Outlined.TextFields, tr("Text")) { editor.open(Tool.Text) },
            Triple(Icons.Outlined.Image, tr("Image")) { image.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            Triple(Icons.Outlined.Crop, tr("Crop & rotate")) { editor.open(Tool.Crop) },
            Triple(Icons.Outlined.AspectRatio, tr("Canvas shape")) { editor.open(Tool.Shape) },
            Triple(Icons.Outlined.Palette, tr("Color")) { editor.open(Tool.Color) },
            Triple(Icons.Outlined.Speed, tr("Speed")) { editor.open(Tool.Speed) },
            Triple(Icons.Outlined.Layers, tr("Placement")) { editor.open(Tool.Placement) },
            Triple(Icons.Outlined.Animation, tr("Transition")) { editor.open(Tool.Transition) },
            Triple(Icons.Outlined.ContentCut, tr("Remove pauses")) { editor.open(Tool.Pauses) },
            Triple(Icons.Outlined.GraphicEq, tr("Enhance audio")) { editor.open(Tool.Audio) },
            Triple(Icons.Outlined.VoiceOverOff, tr("Censor beep")) { editor.open(Tool.Censor) },
            Triple(Icons.AutoMirrored.Outlined.VolumeUp, tr("Volume & fades")) { editor.open(Tool.Volume) },
            Triple(Icons.Outlined.BookmarkAdd, tr("Bookmark")) { editor.toggleBookmark() },
        )
        androidx.compose.foundation.lazy.grid.LazyVerticalGrid(androidx.compose.foundation.lazy.grid.GridCells.Adaptive(96.dp), Modifier.padding(horizontal = 12.dp).padding(bottom = 16.dp)) {
            items(entries.size) { i ->
                val (icon, title, action) = entries[i]
                Column(Modifier.clip(RoundedCornerShape(10.dp)).clickable(role = Role.Button, onClick = close(action)).padding(vertical = 12.dp, horizontal = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(icon, null); Text(title, Modifier.padding(top = 6.dp), fontSize = 12.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center, lineHeight = 14.sp)
                }
            }
        }
    }
    if (exportSheet) ExportSheet(editor) { exportSheet = false }
    editor.exported?.let { Exported(editor, it) }
    editor.message?.let { m -> AlertDialog({ editor.message = null }, text = { Text(m) }, confirmButton = { TextButton({ editor.message = null }) { Text(tr("OK")) } }) }
}

@Composable
private fun Wait(text: String, progress: Float?, onCancel: (() -> Unit)?) {
    Box(Modifier.fillMaxSize().background(Color(0xCC000000)).pointerInput(Unit) { detectTapGestures { } }, Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (progress == null) CircularProgressIndicator() else CircularProgressIndicator({ progress })
            Text(text, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            if (onCancel != null) OutlinedButton(onCancel) { Text(tr("Cancel")) }
        }
    }
}

@Composable
private fun EmptyTimeline(onAdd: () -> Unit) {
    Box(Modifier.fillMaxWidth().height(140.dp).background(Color(0xFF101010)), Alignment.Center) { Button(onAdd) { Icon(Icons.Filled.Add, null); Text(tr("Add videos or photos"), Modifier.padding(start = 8.dp)) } }
}

@Composable
private fun Preview(editor: Editor, onClose: () -> Unit, modifier: Modifier) {
    BoxWithConstraints(modifier, Alignment.Center) {
        val ratio = editor.size.width.toFloat() / editor.size.height
        val byWidth = maxWidth / maxHeight < ratio
        AndroidView(::SurfaceView, Modifier.then(if (byWidth) Modifier.fillMaxWidth().aspectRatio(ratio) else Modifier.fillMaxHeight().aspectRatio(ratio, true))
            .semantics { contentDescription = tr("Preview") }
            .pointerInput(editor.tool) {
                if (editor.tool in listOf(Tool.Text, Tool.Image, Tool.Placement, Tool.Crop)) detectTransformGestures { _, pan, zoom, turn -> editor.gesture(pan.x / size.width, pan.y / size.height, zoom, turn) }
                else detectTapGestures { editor.playPause() }
            }, onRelease = { editor.attach(null) }) { if (it.tag != editor) { it.tag = editor; editor.attach(it) } }
        if (editor.tool == null) IconButton(onClose, Modifier.align(Alignment.TopStart).padding(4.dp).background(Color(0x66000000), androidx.compose.foundation.shape.CircleShape)) { Icon(Icons.AutoMirrored.Filled.ArrowBack, tr("Close project")) }
    }
}

@Composable
private fun Transport(editor: Editor) {
    val edit = editor.saved
    val cuts = remember(edit) { (listOf(0L) + edit.items.flatMap { listOf(it.start, it.end) }).distinct() }
    val marks = remember(edit) { edit.bookmarks.mapNotNull(edit::timeOf) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(clock(editor.time), Modifier.width(68.dp), fontSize = 14.sp)
        Row(Modifier.weight(1f), Arrangement.SpaceEvenly, Alignment.CenterVertically) {
            IconButton({ editor.jump(marks, false) }, enabled = marks.any { it < editor.time - 1000 }) { Icon(Icons.Outlined.BookmarkBorder, tr("Previous bookmark")) }
            IconButton({ editor.jump(cuts, false) }, enabled = editor.time > 0) { Icon(Icons.Filled.SkipPrevious, tr("Previous cut")) }
            IconButton(editor::playPause, enabled = edit.items.isNotEmpty()) { Icon(if (editor.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (editor.playing) tr("Pause") else tr("Play"), Modifier.size(34.dp)) }
            IconButton({ editor.jump(cuts, true) }, enabled = editor.time < edit.duration) { Icon(Icons.Filled.SkipNext, tr("Next cut")) }
            IconButton({ editor.jump(marks, true) }, enabled = marks.any { it > editor.time + 1000 }) { Icon(Icons.Outlined.Bookmark, tr("Next bookmark")) }
        }
        Text(clock(edit.duration), Modifier.width(68.dp), color = Color.Gray, fontSize = 14.sp, textAlign = androidx.compose.ui.text.style.TextAlign.End)
    }
}

@Composable
private fun RowScope.Big(icon: ImageVector, title: String, color: Color = Panel, tint: Color = Color.White, enabled: Boolean = true, onClick: () -> Unit) {
    // Dimmed by color: an alpha layer that goes away took the background with it.
    val ink = if (enabled) tint else tint.copy(alpha = .35f)
    Column(Modifier.weight(1f).height(52.dp).clip(RoundedCornerShape(12.dp)).background(color).clickable(enabled, role = Role.Button, onClick = onClick),
        Arrangement.Center, Alignment.CenterHorizontally) { Icon(icon, null, Modifier.size(20.dp), ink); Text(title, color = ink, fontSize = 12.sp, maxLines = 1) }
}

@Composable
private fun Buttons(editor: Editor, onTools: () -> Unit, onExport: () -> Unit) {
    val any = editor.saved.items.isNotEmpty()
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Big(Icons.Outlined.HighlightAlt, if (editor.mark == null) tr("Start") else tr("End"), if (editor.mark == null) Panel else Color(0xFF4A4000), enabled = any, onClick = editor::markRange)
        Big(Icons.Outlined.Splitscreen, tr("Split"), enabled = any, onClick = editor::split)
        Big(Icons.Outlined.GridView, tr("Tools"), onClick = onTools)
        Big(Icons.Outlined.IosShare, tr("Export"), Color(0xFF1F5B37), enabled = any, onClick = onExport)
    }
    val linked = editor.saved.links.any { group -> group.any { it in editor.selection } }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton({ editor.undo(-1) }, enabled = editor.project.cursor > 0) { Icon(Icons.AutoMirrored.Filled.Undo, tr("Undo")) }
        IconButton({ editor.undo(1) }, enabled = editor.project.cursor < editor.project.history.size - 1) { Icon(Icons.AutoMirrored.Filled.Redo, tr("Redo")) }
        IconToggleButton(editor.snapping, { editor.snapping = it }) { Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_magnet), tr("Snapping"), tint = if (editor.snapping) Yellow else Color.Gray) }
        Big(if (linked) Icons.Filled.LinkOff else Icons.Filled.Link, if (linked) tr("Unlink") else tr("Link"), enabled = linked || editor.selection.size > 1) {
            editor.commit(if (linked) editor.saved.unlink(editor.selection) else editor.saved.link(editor.selection))
            if (linked) editor.selection = setOfNotNull(editor.focus)
        }
        Big(Icons.Filled.SwapHoriz, tr("Move"), enabled = editor.selection.isNotEmpty()) { editor.open(Tool.Move) }
        Big(Icons.AutoMirrored.Filled.VolumeUp, tr("Volume"), enabled = any) { editor.open(Tool.Volume) }
    }
}

@Composable
private fun Actions(editor: Editor) {
    val edit = editor.saved
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        @Composable fun chip(title: String, icon: ImageVector, color: Color = Color.White, onClick: () -> Unit) =
            AssistChip(onClick, { Text(title, color = color, maxLines = 1) }, leadingIcon = { Icon(icon, null, Modifier.size(18.dp), tint = color) })
        val chosen = editor.selection.isNotEmpty() || editor.range != null
        if (chosen) {
            chip(tr("Copy"), Icons.Outlined.ContentCopy, onClick = editor::copy)
            chip(tr("Cut"), Icons.Outlined.ContentCut) { editor.copy(); editor.delete() }
            chip(tr("Delete"), Icons.Outlined.Delete, Accent, editor::delete)
        }
        if (editor.range != null || editor.mark != null) chip(tr("Clear range"), Icons.Outlined.Close) { editor.range = null; editor.mark = null }
        if (editor.clipboard != null) chip(tr("Paste"), Icons.Outlined.ContentPaste, onClick = editor::paste)
        edit.gapAt(editor.time)?.let { gap -> chip(tr("Close gap"), Icons.Outlined.Compress) { editor.commit(edit.closeGap(gap)) } }
        edit.joinAt(editor.time, SECOND / 4)?.let { j -> chip(tr(j.transition?.style?.title ?: tr("Transition")), if (j.transition == null) Icons.Filled.Add else Icons.Outlined.Animation, Orange) { editor.open(Tool.Transition) } }
        for (o in edit.overlaysAt(editor.time)) chip(if (o.image != null) tr("Image") else o.text.take(24).replace('\n', ' '), if (o.image != null) Icons.Outlined.Image else Icons.Outlined.TextFields, Color(0xFFE08BFA)) { editor.open(if (o.image != null) Tool.Image else Tool.Text, o) }
    }
}

// ---------------------------------------------------------------- export

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ExportSheet(editor: Editor, onClose: () -> Unit) {
    val full = editor.size
    val short = min(full.width, full.height)
    var size by remember { mutableStateOf<Int?>(null) }
    var hevc by remember { mutableStateOf(false) }
    ModalBottomSheet(onClose, containerColor = Panel) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(tr("Export %s", clock(editor.saved.duration)), style = MaterialTheme.typography.titleLarge)
            Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                FilterChip(size == null, { size = null }, { Text("${full.width} × ${full.height}") })
                for (s in listOf(2160, 1440, 1080, 720, 480).filter { it < short }) FilterChip(size == s, { size = s }, { Text("${s}p") })
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!hevc, { hevc = false }, { Text(tr("H.264, plays everywhere")) }); FilterChip(hevc, { hevc = true }, { Text(tr("H.265, smaller")) })
            }
            Button({ onClose(); editor.export(size, hevc) }, Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(Color(0xFF2B7A4B), Color.White)) { Text(tr("Export")) }
        }
    }
}

@Composable
private fun Exported(editor: Editor, file: File) {
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) editor.saveToGallery(file) else editor.message = tr("Without the permission it can only be shared") }
    AlertDialog({ editor.exported = null }, title = { Text(tr("Video ready")) }, text = { Text("${file.name}, ${"%.1f".format(max(.1, file.length() / 1e6))} MB") },
        confirmButton = {
            TextButton({
                if (Build.VERSION.SDK_INT >= 29) editor.saveToGallery(file) else permission.launch(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }) { Text(tr("Save to gallery")) }
        },
        dismissButton = {
            TextButton({ editor.exported = null }) { Text(tr("Close")) }
            TextButton({
                val uri: Uri = FileProvider.getUriForFile(context, "app.editz.files", file)
                val send = Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                send.clipData = ClipData.newRawUri(null, uri)
                context.startActivity(Intent.createChooser(send, null))
            }) { Text(tr("Share")) }
        })
}
