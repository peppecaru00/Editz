package app.editz

import kotlinx.serialization.Serializable
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToLong

/** Every time is in microseconds. Source times are `Double` so speed changes never accumulate rounding. */
const val SECOND = 1_000_000L
const val FRAME = SECOND / 30

fun newId(): String = UUID.randomUUID().toString()

@Serializable
enum class Kind { VIDEO, PHOTO, AUDIO }

/** Imported media. Files are copied into the project and never modified. */
@Serializable
data class Source(
    val id: String, val name: String, val file: String, val kind: Kind, val duration: Long,
    val width: Int = 0, val height: Int = 0, val hasAudio: Boolean = false,
)

@Serializable
data class Crop(val x: Float = .5f, val y: Float = .5f, val zoom: Float = 1f, val rotation: Float = 0f)

/** Where the picture sits on the canvas when videos overlap. Edges hide parts of it without rescaling. */
@Serializable
data class Placement(
    val x: Float = .5f, val y: Float = .5f, val w: Float = 1f, val h: Float = 1f, val fill: Boolean = true,
    val left: Float = 0f, val top: Float = 0f, val right: Float = 0f, val bottom: Float = 0f,
)

@Serializable
data class Grade(
    val look: Look = Look.Natural, val lut: String? = null, val amount: Float = 1f, val exposure: Float = 0f,
    val contrast: Float = 0f, val highlights: Float = 0f, val shadows: Float = 0f, val saturation: Float = 0f,
    val warmth: Float = 0f, val tint: Float = 0f,
)

@Serializable
enum class Look(val title: String) {
    Natural("Natural"), Warm("Warm"), Cool("Cool shadows"), Cinema("Cinema"), Mono("Mono"), Portrait("Portrait"),
    Daylight("Daylight"), GoldenHour("Golden hour"), MutedFilm("Muted film"), RichContrast("Rich contrast"),
    Pastel("Pastel"), Night("Night"), Silver("Silver"), Ink("Ink")
}

@Serializable
enum class Font(val title: String, val family: String) {
    Sans("Sans", "sans-serif"), Medium("Medium", "sans-serif-medium"), Black("Heavy", "sans-serif-black"),
    Condensed("Condensed", "sans-serif-condensed"), Serif("Serif", "serif"), Mono("Mono", "monospace"),
    Casual("Casual", "casual"), Cursive("Cursive", "cursive")
}

/** A title or an image. It is stored on each clip it covers, in source time, so it follows the footage through edits. */
@Serializable
data class Overlay(
    val id: String = newId(), val from: Double = 0.0, val to: Double = 0.0,
    val text: String = "", val image: String? = null,
    val x: Float = .5f, val y: Float = .8f, val size: Float = .08f, val opacity: Float = 1f,
    val font: Font = Font.Medium, val bold: Boolean = false, val color: Int = -1,
    val outline: Boolean = false, val shadow: Boolean = true, val background: Int = 0, val fade: Boolean = false,
)

interface Item {
    val id: String
    val source: String
    val start: Long
    val length: Long
    val from: Double
    val speed: Float
    val end get() = start + length
    val to get() = from + length * speed.toDouble()
    fun sourceAt(time: Long) = from + (time - start) * speed.toDouble()
    fun timeAt(sourceTime: Double) = start + ((sourceTime - from) / speed).roundToLong()
    operator fun contains(time: Long) = time in start until end
    fun overlaps(a: Long, b: Long) = start < b && a < end
}

@Serializable
data class Clip(
    override val id: String = newId(), override val source: String, override val start: Long, override val length: Long,
    override val from: Double = 0.0, override val speed: Float = 1f, val layer: Int = 0,
    /** The source has no sound, so this clip ripples by itself like a linked pair does. */
    val silent: Boolean = false,
    val crop: Crop? = null, val flipX: Boolean = false, val flipY: Boolean = false,
    val placement: Placement? = null, val grade: Grade? = null, val overlays: List<Overlay> = emptyList(),
) : Item

@Serializable
enum class Wave { Sine, Triangle, Square }

/** A beep replacing the sound between two source times. */
@Serializable
data class Censor(
    val id: String = newId(), val from: Double, val to: Double, val frequency: Float = 1000f,
    val levelDb: Float = -18f, val wave: Wave = Wave.Sine, val pulse: Boolean = false,
)

@Serializable
enum class FilterKind(val title: String) { Denoise("Noise reduction"), LowCut("Low-cut filter"), Eq("Voice EQ"), Gain("Output gain") }

@Serializable
data class Filter(
    val kind: FilterKind, val amount: Float, val frequency: Float = 1800f, val enabled: Boolean = true, val id: String = newId(),
)

@Serializable
data class Sound(
    override val id: String = newId(), override val source: String, override val start: Long, override val length: Long,
    override val from: Double = 0.0, override val speed: Float = 1f,
    val volumeDb: Float = 0f, val muted: Boolean = false, val fadeIn: Long = 0, val fadeOut: Long = 0,
    val filters: List<Filter> = emptyList(), val censors: List<Censor> = emptyList(),
) : Item {
    val gain get() = if (muted) 0f else 10f.pow(volumeDb / 20)
}

@Serializable
enum class Style(val title: String, val overlaps: Boolean = true) {
    Dissolve("Dissolve"), FadeColor("Fade through color", false), Wipe("Wipe"),
    Whip("Whip pan"), Flash("Flash Cut"), Defocus("Defocus")
}

/** Belongs to these exact neighbours. A null side is the beginning or the end of the project. */
@Serializable
data class Transition(
    val id: String = newId(), val left: String?, val right: String?, val style: Style = Style.Dissolve,
    val duration: Long = SECOND / 2, val color: Int = 0xFF000000.toInt(), val angle: Float = 0f, val hardEdge: Boolean = false,
    val flashes: Int = 3, val strength: Float = .5f,
) {
    /** How far the right clip starts before the left one ends. */
    val overlap get() = if (style.overlaps) duration else 0
}

@Serializable
data class Bookmark(val id: String = newId(), val label: String = "", val source: String? = null, val time: Double)

@Serializable
data class Edit(
    val clips: List<Clip> = emptyList(), val sounds: List<Sound> = emptyList(), val links: List<Set<String>> = emptyList(),
    val transitions: List<Transition> = emptyList(), val bookmarks: List<Bookmark> = emptyList(),
    /** Null follows the first clip on the timeline. */
    val canvas: Canvas? = null,
) {
    val items: List<Item> get() = clips + sounds
    val duration: Long get() = items.maxOfOrNull { it.end } ?: 0
    val allIds: Set<String> get() = items.mapTo(HashSet()) { it.id }
    fun clip(id: String?) = clips.find { it.id == id }
    fun sound(id: String?) = sounds.find { it.id == id }
}

@Serializable
data class Canvas(val width: Int, val height: Int)

data class Clipboard(val clips: List<Clip>, val sounds: List<Sound>, val links: List<Set<String>>, val length: Long)

enum class MoveScope(val title: String) { Selected("Selected only"), Left("With left"), Right("With right"), Both("Both sides") }

// ---------------------------------------------------------------- selection and links

fun Edit.expand(ids: Set<String>): Set<String> = ids + links.filter { group -> group.any { it in ids } }.flatten()

/** Clips whose removal closes the gap: linked picture and sound, or picture whose source never had sound. */
private fun Edit.ripples(clip: Clip): Boolean =
    clip.silent || links.any { group -> clip.id in group && sounds.any { it.id in group } }

private fun Edit.rippling(): Set<String> = expand(clips.filter(::ripples).mapTo(HashSet()) { it.id })

fun Edit.unlink(ids: Set<String>): Edit = copy(links = links.filter { group -> group.none { it in ids } })

fun Edit.link(ids: Set<String>): Edit {
    val group = expand(ids)
    return if (group.size < 2) this else copy(links = links.filter { it.none(group::contains) } + listOf(group))
}

fun Edit.interval(ids: Set<String>): LongRange? {
    val chosen = items.filter { it.id in ids }
    return if (chosen.isEmpty()) null else chosen.minOf { it.start }..chosen.maxOf { it.end }
}

private fun Edit.mapItems(ids: Set<String>, clip: (Clip) -> Clip = { it }, sound: (Sound) -> Sound = { it }) = copy(
    clips = clips.map { if (it.id in ids) clip(it) else it }, sounds = sounds.map { if (it.id in ids) sound(it) else it },
)

fun Edit.editClips(ids: Set<String>, change: (Clip) -> Clip) = mapItems(ids, clip = change)
fun Edit.editSounds(ids: Set<String>, change: (Sound) -> Sound) = mapItems(ids, sound = change)

private fun Edit.shift(ids: Set<String>, delta: Long) =
    if (delta == 0L) this else mapItems(ids, { it.copy(start = it.start + delta) }, { it.copy(start = it.start + delta) })

/** Drop relations that no longer describe the timeline. A transition never jumps to a replacement neighbour. */
fun Edit.pruned(): Edit {
    val ids = allIds
    return copy(
        links = links.map { group -> group.filterTo(HashSet()) { it in ids } }.filter { it.size > 1 },
        transitions = transitions.filter { t ->
            val left = clip(t.left)
            val right = clip(t.right)
            when {
                t.left != null && left == null || t.right != null && right == null -> false
                left != null && right != null -> abs(left.end - right.start - t.overlap) <= 2
                left != null -> clips.none { it.start >= left.end - 2 && it.id != left.id }
                right != null -> right.start == 0L
                else -> false
            }
        },
    )
}

// ---------------------------------------------------------------- cutting

fun Edit.transitionAt(time: Long): Transition? = transitions.find { t ->
    val left = clip(t.left)
    val right = clip(t.right)
    left != null && right != null && t.overlap > 0 && time > right.start && time < left.end
}

private fun Sound.before(time: Long) = copy(length = time - start, fadeIn = min(fadeIn, time - start), fadeOut = 0)
private fun Sound.after(time: Long, id: String) =
    copy(id = id, start = time, length = end - time, from = sourceAt(time), fadeIn = 0, fadeOut = min(fadeOut, end - time))

/** Split everything in [ids] at [time]. The first half keeps its identity. Returns the edit and old id → right half. */
fun Edit.split(time: Long, ids: Set<String> = allIds): Pair<Edit, Map<String, String>> {
    if (transitionAt(time) != null) return this to emptyMap()
    val halves = items.filter { it.id in ids && time > it.start && time < it.end }.associate { it.id to newId() }
    if (halves.isEmpty()) return this to halves
    fun <T : Item> cut(list: List<T>, before: (T) -> T, after: (T, String) -> T) =
        list.flatMap { item -> halves[item.id]?.let { listOf(before(item), after(item, it)) } ?: listOf(item) }
    val crossed = items.associateBy { it.id }
    // A linked partner entirely after the cut belongs with the right-hand halves.
    val groups = links.flatMap { group ->
        if (group.none { it in halves }) listOf(group) else {
            val right = group.mapNotNull { halves[it] ?: it.takeIf { id -> (crossed[id]?.start ?: 0) >= time } }.toSet()
            val left = group.filterTo(HashSet()) { it in halves || (crossed[it]?.start ?: 0) < time }
            listOf(left, right).filter { it.size > 1 }
        }
    }
    return copy(
        clips = cut(clips, { it.copy(length = time - it.start) }, { it, id -> it.copy(id = id, start = time, length = it.end - time, from = it.sourceAt(time)) }),
        sounds = cut(sounds, { it.before(time) }, { it, id -> it.after(time, id) }),
        links = groups,
        transitions = transitions.map { t -> t.left?.let { halves[it] }?.let { t.copy(left = it) } ?: t },
    ) to halves
}

/** Isolate the part of [ids] inside a range. Returns the edit and the ids of the pieces inside. */
fun Edit.isolate(ids: Set<String>, range: LongRange?): Pair<Edit, Set<String>> {
    if (range == null) return this to ids
    val (first, a) = split(range.first, ids)
    val (second, b) = first.split(range.last, ids + a.values)
    val pieces = ids + a.values + b.values
    return second to second.items.filter { it.id in pieces && it.start >= range.first && it.end <= range.last }.mapTo(HashSet()) { it.id }
}

fun union(ranges: List<LongRange>): List<LongRange> {
    val result = ArrayList<LongRange>()
    for (r in ranges.sortedBy { it.first }) {
        val last = result.lastOrNull()
        if (last != null && r.first <= last.last) result[result.size - 1] = last.first..max(last.last, r.last) else result += r
    }
    return result
}

/**
 * Remove items. Linked picture and sound close the gap they leave; an unlinked component leaves
 * the gap and moves nothing. Independent sound keeps its position. Returns the edit and where [playhead] lands.
 */
fun Edit.remove(ids: Set<String>, playhead: Long = 0): Pair<Edit, Long> {
    val moving = rippling()
    val closing = union(clips.filter { it.id in ids && ripples(it) && (it.silent || expand(setOf(it.id)).all(ids::contains)) }.map { it.start..it.end })
    val remaining = clips.filter { it.id !in ids && it.id in moving }
    val gaps = closing.mapNotNull { r ->
        val start = max(r.first, remaining.filter { it.start < r.first }.maxOfOrNull { it.end } ?: r.first)
        val end = min(r.last, remaining.filter { it.start >= r.first }.minOfOrNull { it.start } ?: r.last)
        if (end > start) start..end else null
    }
    var result = copy(clips = clips.filter { it.id !in ids }, sounds = sounds.filter { it.id !in ids })
    for (clip in remaining) {
        val delta = gaps.filter { it.first <= clip.start }.sumOf { it.last - it.first }
        // Two linked pictures share one shift, taken from the earliest.
        val group = expand(setOf(clip.id))
        if (remaining.filter { it.id in group }.minBy { it.start }.id == clip.id) result = result.shift(group, -delta)
    }
    val removed = gaps.sumOf { min(it.last - it.first, max(0, playhead - it.first)) }
    result = result.pruned()
    return result to (playhead - removed).coerceIn(0, result.duration)
}

fun Edit.removeRange(ids: Set<String>, range: LongRange?, playhead: Long = 0): Pair<Edit, Long> {
    val (edit, inside) = isolate(ids, range)
    return edit.remove(inside, playhead)
}

/** Open [length] of empty time at [time], splitting whatever crosses it. */
fun Edit.insertTime(time: Long, length: Long): Edit {
    val edit = split(time).first
    return edit.shift(edit.items.filter { it.start >= time }.mapTo(HashSet()) { it.id }, length).pruned()
}

/** Empty picture time shared by every lane at [time], which can be closed without touching any media. */
fun Edit.gapAt(time: Long): LongRange? {
    if (items.any { time in it }) return null
    val end = items.filter { it.start >= time }.minOfOrNull { it.start } ?: return null
    return (items.filter { it.end <= time }.maxOfOrNull { it.end } ?: 0)..end
}

fun Edit.closeGap(gap: LongRange): Edit =
    shift(items.filter { it.start >= gap.last }.mapTo(HashSet()) { it.id }, gap.first - gap.last).pruned()

// ---------------------------------------------------------------- adding media

fun clipsFor(sources: List<Source>): Clipboard {
    val clips = ArrayList<Clip>()
    val sounds = ArrayList<Sound>()
    val links = ArrayList<Set<String>>()
    var time = 0L
    for (s in sources) {
        val clip = Clip(source = s.id, start = time, length = s.duration, silent = !s.hasAudio)
        clips += clip
        if (s.hasAudio) {
            val sound = Sound(source = s.id, start = time, length = s.duration)
            sounds += sound
            links += setOf(clip.id, sound.id)
        }
        time += s.duration
    }
    return Clipboard(clips, sounds, links, time)
}

fun Edit.copyItems(ids: Set<String>, range: LongRange?): Clipboard {
    val (edit, inside) = isolate(ids, range)
    val span = edit.interval(inside) ?: return Clipboard(emptyList(), emptyList(), emptyList(), 0)
    val part = Edit(edit.clips.filter { it.id in inside }, edit.sounds.filter { it.id in inside }, edit.links).pruned().shift(inside, -span.first)
    return Clipboard(part.clips, part.sounds, part.links, span.last - span.first)
}

/** Linked footage opens time for itself; a lone picture or sound is laid over what is there. */
fun Edit.paste(board: Clipboard, time: Long): Pair<Edit, Set<String>> {
    val whole = board.clips.isNotEmpty() && (board.sounds.isNotEmpty() || board.clips.all { it.silent })
    // Inside a transition there is no single cut to open, so use its end.
    val at = transitionAt(time)?.let { clip(it.left)!!.end } ?: time
    val base = if (whole) insertTime(at, board.length) else this
    val ids = HashMap<String, String>()
    val overlays = HashMap<String, String>()
    fun fresh(id: String) = ids.getOrPut(id, ::newId)
    val layer = (clips.maxOfOrNull { it.layer } ?: -1) + 1
    val clips = board.clips.map { c ->
        c.copy(id = fresh(c.id), start = c.start + at, layer = c.layer + layer,
            overlays = c.overlays.map { it.copy(id = overlays.getOrPut(it.id, ::newId)) })
    }
    val sounds = board.sounds.map { it.copy(id = fresh(it.id), start = it.start + at) }
    return base.copy(clips = base.clips + clips, sounds = base.sounds + sounds,
        links = base.links + board.links.map { group -> group.mapTo(HashSet(), ::fresh) }).pruned() to ids.values.toSet()
}

// ---------------------------------------------------------------- timing

/** Give [ids] new lengths. Footage that ripples pushes or pulls everything linked after it. */
private fun Edit.resize(ids: Set<String>, change: (Item) -> Triple<Long, Double, Float>): Edit {
    val moving = rippling()
    var result = this
    val old = clips.filter { it.id in ids }.sortedBy { it.start }
    for (clip in old) {
        val now = result.clip(clip.id)!!
        val (length, from, speed) = change(now)
        val group = result.expand(setOf(clip.id)).filterTo(HashSet()) { it in ids }
        val delta = length - now.length
        val later = if (clip.id !in moving) emptySet()
            else result.clips.filter { it.id in moving && it.id !in group && it.start > now.start }.flatMapTo(HashSet()) { result.expand(setOf(it.id)) }
        result = result.editClips(setOf(clip.id)) { it.copy(length = length, from = from, speed = speed) }
            .editSounds(group) { s ->
                if (s.start != now.start || s.length != now.length) { val (l, f, v) = change(s); s.copy(length = l, from = f, speed = v) }
                else s.copy(length = length, from = s.from + (from - now.from), speed = speed)
            }.shift(later, delta)
    }
    val paired = old.flatMapTo(HashSet()) { expand(setOf(it.id)) }
    result = result.editSounds(ids - paired) { s -> val (l, f, v) = change(s); s.copy(length = l, from = f, speed = v) }
    return result.editSounds(ids) { it.copy(fadeIn = min(it.fadeIn, it.length), fadeOut = min(it.fadeOut, it.length)) }.fitTransitions()
}

fun Edit.setSpeed(ids: Set<String>, speed: Float): Edit = resize(ids) { item ->
    Triple(max(FRAME, ((item.to - item.from) / speed).roundToLong()), item.from, speed)
}

/** Move one edge of an item and its linked partners. [delta] is positive to the right. */
fun Edit.trim(id: String, left: Boolean, delta: Long, sources: Map<String, Source>): Edit {
    val ids = expand(setOf(id))
    // One clamp for the whole group keeps picture and sound in sync.
    val amount = items.filter { it.id in ids }.fold(delta) { d, item ->
        val source = sources[item.source] ?: return this
        val still = source.kind == Kind.PHOTO
        if (left) d.coerceIn(if (still) -3600 * SECOND else -(item.from / item.speed).toLong(), max(0, item.length - FRAME))
        else d.coerceIn(-max(0, item.length - FRAME), if (still) 3600 * SECOND else max(0, ((source.duration - item.to) / item.speed).toLong()))
    }
    val edit = resize(ids) { item ->
        if (left) Triple(item.length - amount, if (sources[item.source]?.kind == Kind.PHOTO) 0.0 else max(0.0, item.from + amount * item.speed.toDouble()), item.speed)
        else Triple(item.length + amount, item.from, item.speed)
    }
    // An independent item has nothing to ripple, so its other edge must stay put.
    return if (left && ids.none { it in rippling() }) edit.shift(ids, amount) else edit
}

fun Edit.move(ids: Set<String>, delta: Long): Edit {
    val span = interval(ids) ?: return this
    val amount = max(-span.first, delta)
    val moved = shift(ids, amount)
    // A newly dropped overlay comes forward; adjusting an existing overlap keeps its order.
    fun crossing(edit: Edit) = edit.clips.filter { it.id in ids }.flatMap { a ->
        edit.clips.filter { it.id !in ids && it.overlaps(a.start, a.end) }.map { a.id to it.id }
    }.toSet()
    val front = (clips.maxOfOrNull { it.layer } ?: 0) + 1
    val low = clips.filter { it.id in ids }.minOfOrNull { it.layer } ?: 0
    val raised = if ((crossing(moved) - crossing(this)).isEmpty()) moved else moved.editClips(ids) { it.copy(layer = it.layer - low + front) }
    return raised.pruned()
}

/** The selection plus the unbroken run of neighbours on either side. */
fun Edit.neighbours(ids: Set<String>, scope: MoveScope): Set<String> {
    fun walk(right: Boolean): Set<String> {
        val result = expand(ids).toMutableSet()
        while (true) {
            fun next(all: List<Item>) = all.filter { it.id in result }.flatMap { a ->
                all.filter { b -> b.id !in result && (if (right) abs(b.start - a.end) <= 2 || transitions.any { it.left == a.id && it.right == b.id }
                    else abs(b.end - a.start) <= 2 || transitions.any { it.right == a.id && it.left == b.id }) }
            }.map { it.id }
            val linked = links.filter { group -> clips.any { it.id in group } }.flatten().toSet()
            val more = next(clips) + next(sounds.filter { it.id !in linked })
            if (more.isEmpty()) return result
            result += expand(more.toSet())
        }
    }
    return when (scope) {
        MoveScope.Selected -> expand(ids)
        MoveScope.Left -> walk(false)
        MoveScope.Right -> walk(true)
        MoveScope.Both -> walk(false) + walk(true)
    }
}

fun Edit.snapPoints(excluding: Set<String> = emptySet()): List<Long> = buildList {
    add(0L)
    items.filter { it.id !in excluding }.forEach { add(it.start); add(it.end) }
    bookmarks.forEach { b -> timeOf(b)?.let(::add) }
}.distinct()

fun snap(time: Long, points: List<Long>, tolerance: Long): Long =
    points.minByOrNull { abs(it - time) }?.takeIf { abs(it - time) <= tolerance } ?: time

// ---------------------------------------------------------------- transitions

data class Join(val left: String?, val right: String?, val time: Long, val transition: Transition?)

/** The cut nearest to [time], including the beginning and end of the picture. */
fun Edit.joinAt(time: Long, tolerance: Long = FRAME): Join? {
    if (clips.isEmpty()) return null
    val joins = transitions.mapNotNull { t ->
        val left = clip(t.left)
        val right = clip(t.right)
        val at = when { left == null -> 0L; right == null -> left.end; else -> (left.end + right.start) / 2 }
        Join(t.left, t.right, at, t).takeIf { abs(at - time) <= max(tolerance, t.duration / 2) }
    } + clips.flatMap { a -> clips.filter { b -> b.id != a.id && abs(b.start - a.end) <= 2 }.map { b -> Join(a.id, b.id, a.end, null) } }
        .filter { j -> transitions.none { it.left == j.left || it.right == j.right } && abs(j.time - time) <= tolerance }
    val first = clips.minBy { it.start }
    val last = clips.maxBy { it.end }
    val edges = listOfNotNull(
        Join(null, first.id, 0, null).takeIf { first.start == 0L && time <= tolerance && transitions.none { it.right == first.id } },
        Join(last.id, null, last.end, null).takeIf { abs(last.end - time) <= tolerance && transitions.none { it.left == last.id } },
    )
    return (joins + edges).minByOrNull { abs(it.time - time) }
}

/** The longest transition both neighbours can hold next to their other transitions. */
fun Edit.transitionLimit(left: String?, right: String?): Long = listOfNotNull(
    clip(left)?.let { c -> c.length - (transitions.find { it.right == c.id }?.duration ?: 0) - FRAME },
    clip(right)?.let { c -> c.length - (transitions.find { it.left == c.id }?.duration ?: 0) - FRAME },
).minOrNull()?.coerceAtLeast(0) ?: 0

fun Edit.setTransition(left: String?, right: String?, value: Transition?): Edit {
    val old = transitions.find { it.left == left && it.right == right }
    var edit = copy(transitions = transitions.filter { it !== old })
    val fitted = value?.copy(duration = min(value.duration, edit.transitionLimit(left, right)))?.takeIf { it.duration >= FRAME }
    if (left != null && right != null) {
        val anchor = clip(right)!!
        val delta = (old?.overlap ?: 0) - (fitted?.overlap ?: 0)
        val moving = rippling()
        val later = if (right in moving) clips.filter { it.id in moving && it.id != left && it.start >= anchor.start }.flatMap { expand(setOf(it.id)) }.toSet()
            else expand(setOf(right))
        edit = edit.shift(later, delta)
    }
    return if (fitted == null) edit.pruned() else edit.copy(transitions = edit.transitions + fitted).pruned()
}

/** After trims and speed changes, shorten transitions that no longer fit. */
private fun Edit.fitTransitions(): Edit = transitions.fold(this) { edit, t ->
    if (t.duration <= edit.transitionLimit(t.left, t.right)) edit else edit.setTransition(t.left, t.right, t)
}.pruned()

// ---------------------------------------------------------------- overlays, bookmarks, pauses

fun Edit.overlay(id: String): Overlay? = clips.firstNotNullOfOrNull { c -> c.overlays.find { it.id == id } }

fun Edit.overlayRange(id: String): LongRange? {
    val parts = clips.flatMap { c -> c.overlays.filter { it.id == id }.map { max(c.start, c.timeAt(it.from))..min(c.end, c.timeAt(it.to)) } }.filter { it.last > it.first }
    return if (parts.isEmpty()) null else parts.minOf { it.first }..parts.maxOf { it.last }
}

/** Place [value] over a project range by writing it on every clip underneath. Null removes it. */
fun Edit.setOverlay(id: String, value: Overlay?, range: LongRange?): Edit = copy(clips = clips.map { c ->
    val others = c.overlays.filter { it.id != id }
    if (value == null || range == null || !c.overlaps(range.first, range.last)) c.copy(overlays = others)
    else c.copy(overlays = others + value.copy(id = id, from = c.sourceAt(max(c.start, range.first)), to = c.sourceAt(min(c.end, range.last))))
})

fun Edit.overlaysAt(time: Long): List<Overlay> = clips.filter { time in it }.sortedBy { it.layer }
    .flatMap { c -> val t = c.sourceAt(time); c.overlays.filter { t >= it.from - 1 && t < it.to } }.distinctBy { it.id }

fun Edit.timeOf(mark: Bookmark): Long? =
    if (mark.source == null) mark.time.toLong()
    else items.find { it.source == mark.source && mark.time >= it.from && mark.time < it.to }?.timeAt(mark.time)

fun Edit.addBookmark(time: Long): Edit {
    val under = clips.filter { time in it }.maxByOrNull { it.layer } ?: sounds.find { time in it }
    return copy(bookmarks = bookmarks + if (under == null) Bookmark(time = time.toDouble()) else Bookmark(source = under.source, time = under.sourceAt(time)))
}

/** Pause cuts shortened by the padding kept around speech, as project ranges for one sound. */
fun pauseRanges(sound: Sound, pauses: List<ClosedFloatingPointRange<Double>>, padding: Long): List<LongRange> = pauses.mapNotNull { p ->
    val a = max(sound.start, sound.timeAt(p.start) + padding)
    val b = min(sound.end, sound.timeAt(p.endInclusive) - padding)
    if (b - a >= FRAME) a..b else null
}

fun Edit.removeRanges(ranges: List<LongRange>, ids: Set<String>): Edit {
    var edit = this
    var targets = ids
    // From the end, so earlier ranges keep their times.
    for (r in union(ranges).asReversed()) {
        val known = edit.allIds
        val (isolated, inside) = edit.isolate(targets, r)
        targets = targets + (isolated.allIds - known)
        edit = isolated.remove(inside).first
    }
    return edit
}

// ---------------------------------------------------------------- lanes

/** Rows for drawing. Neighbours joined by a transition share a row and meet at its middle. */
fun Edit.rows(): Pair<Map<String, Int>, Map<String, LongRange>> {
    val spans = HashMap<String, LongRange>()
    for (item in items) spans[item.id] = item.start..item.end
    for (t in transitions) {
        val a = clip(t.left) ?: continue
        val b = clip(t.right) ?: continue
        val middle = (a.end + b.start) / 2
        for ((x, y) in listOf(a.id to b.id) + expand(setOf(a.id)).flatMap { x -> expand(setOf(b.id)).map { x to it } }) {
            if (clip(x) == null != (clip(y) == null)) continue
            val left = spans[x]!!
            val right = spans[y]!!
            if (left.last > right.first && left.first < right.first) { spans[x] = left.first..min(left.last, middle); spans[y] = max(right.first, middle)..right.last }
        }
    }
    fun crossing(a: String, b: String) = spans[a]!!.first < spans[b]!!.last && spans[b]!!.first < spans[a]!!.last
    val rows = HashMap<String, Int>()
    for (c in clips.sortedWith(compareBy({ it.layer }, { it.start }))) rows[c.id] = clips.filter { it.id in rows && crossing(it.id, c.id) }.maxOfOrNull { rows[it.id]!! + 1 } ?: 0
    val audio = HashMap<String, Int>()
    for (s in sounds.sortedBy { it.start }) {
        val used = audio.filterKeys { crossing(it, s.id) }.values
        audio[s.id] = generateSequence(0) { it + 1 }.first { it !in used }
    }
    return (rows + audio) to spans
}

/**
 * Decoder tracks for the compositor, where track 0 is drawn on top. Overlapping clips respect their
 * layer order; the two sides of a transition only need different tracks.
 */
fun Edit.tracks(): Map<String, Int> {
    val partners = transitions.filter { it.overlap > 0 }.map { setOf(it.left, it.right) }
    val result = LinkedHashMap<String, Int>()
    for (c in clips.sortedWith(compareBy({ -it.layer }, { it.start }))) {
        val placed = clips.filter { it.id in result && it.overlaps(c.start, c.end) }
        val (joined, stacked) = placed.partition { setOf(it.id, c.id) in partners }
        val lowest = (stacked.maxOfOrNull { result[it.id]!! } ?: -1) + 1
        val used = joined.map { result[it.id] }
        result[c.id] = generateSequence(lowest) { it + 1 }.first { it !in used }
    }
    return result
}
