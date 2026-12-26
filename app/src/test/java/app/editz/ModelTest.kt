package app.editz

import org.junit.Assert.*
import org.junit.Test

class ModelTest {
    private val a = Source("A", "a", "a.mp4", Kind.VIDEO, 10 * SECOND, 1920, 1080, true)
    private val b = Source("B", "b", "b.mp4", Kind.VIDEO, 6 * SECOND, 1920, 1080, true)
    private val photo = Source("P", "p", "p.jpg", Kind.PHOTO, 3 * SECOND, 800, 600)
    private val sources = listOf(a, b, photo).associateBy { it.id }
    private fun edit(vararg s: Source) = Edit().paste(clipsFor(s.toList()), 0).first
    private fun Edit.of(s: Source) = clips.filter { it.source == s.id }.sortedBy { it.start }
    /** Every linked pair must still play the same source moment. */
    private fun Edit.checkSync() {
        for (group in links) for (c in clips.filter { it.id in group }) for (s in sounds.filter { it.id in group }) {
            assertEquals(c.start, s.start); assertEquals(c.length, s.length); assertEquals(c.from, s.from, .01); assertEquals(c.speed, s.speed)
        }
    }

    @Test fun deletingLinkedFootageClosesTheGap() {
        val e = edit(a, b, photo)
        val (cut, playhead) = e.removeRange(e.allIds, 2 * SECOND..5 * SECOND, 6 * SECOND)
        assertEquals(16 * SECOND, cut.duration)
        assertEquals(3 * SECOND, playhead)
        assertEquals(7 * SECOND, cut.of(b)[0].start)
        assertEquals(13 * SECOND, cut.of(photo)[0].start)
        assertEquals(5.0 * SECOND, cut.of(a)[1].from, 0.0)
        cut.checkSync()
    }

    @Test fun deletingUnlinkedPictureLeavesTheGap() {
        val e = edit(a, b).let { it.unlink(it.expand(setOf(it.of(a)[0].id))) }
        val cut = e.remove(setOf(e.of(a)[0].id)).first
        assertEquals(10 * SECOND, cut.of(b)[0].start)
        assertEquals(2, cut.sounds.size)
        assertNull(cut.gapAt(SECOND)) // the sound is still there
    }

    @Test fun detachedMusicStaysPutWhenFootageRipples() {
        val e = edit(a, b).let { it.copy(sounds = it.sounds + Sound("music", "M", 4 * SECOND, 8 * SECOND)) }
        val cut = e.remove(e.expand(setOf(e.of(a)[0].id))).first
        assertEquals(0L, cut.of(b)[0].start)
        assertEquals(4 * SECOND, cut.sound("music")!!.start)
    }

    @Test fun trimmingRipplesAndStopsAtTheSource() {
        val e = edit(a, b)
        val id = e.of(a)[0].id
        val left = e.trim(id, true, 2 * SECOND, sources)
        assertEquals(0L, left.of(a)[0].start); assertEquals(2.0 * SECOND, left.of(a)[0].from, 0.0); assertEquals(8 * SECOND, left.of(b)[0].start)
        assertEquals(e.clips.map { it.start to it.length }, left.trim(id, true, -9 * SECOND, sources).clips.map { it.start to it.length })
        assertEquals(e, e.trim(id, false, 5 * SECOND, sources))
        left.checkSync()
        assertEquals(5 * SECOND, edit(photo).let { it.trim(it.clips[0].id, false, 2 * SECOND, sources) }.duration)
    }

    @Test fun speedChangesLengthAndKeepsSync() {
        val e = edit(a, b)
        val fast = e.setSpeed(e.expand(setOf(e.of(a)[0].id)), 2f)
        assertEquals(5 * SECOND, fast.of(b)[0].start)
        fast.checkSync()
        val halves = fast.split(2 * SECOND).first
        assertEquals(4.0 * SECOND, halves.of(a)[1].from, 0.0)
        halves.checkSync()
        assertEquals(e.duration, fast.setSpeed(e.expand(setOf(e.of(a)[0].id)), 1f).duration)
    }

    @Test fun transitionOverlapsThenRestores() {
        val e = edit(a, b, photo)
        val (left, right) = e.of(a)[0].id to e.of(b)[0].id
        val t = e.setTransition(left, right, Transition(left = left, right = right, duration = SECOND))
        assertEquals(e.duration - SECOND, t.duration)
        assertEquals(9 * SECOND, t.clip(right)!!.start)
        assertEquals(2, t.tracks().values.toSet().size)
        assertEquals(setOf(0), t.rows().first.filterKeys { t.clip(it) != null }.values.toSet())
        t.checkSync()
        assertEquals(e, t.setTransition(left, right, null))
        assertEquals("inside a transition there is nothing to split", t, t.split(9 * SECOND + SECOND / 2).first)
        // Splitting the outgoing clip hands the transition to its right half.
        val s = t.split(3 * SECOND).first
        assertEquals(1, s.transitions.size); assertEquals(s.of(a)[1].id, s.transitions[0].left)
        // Deleting a neighbour removes the transition rather than reassigning it.
        assertTrue(t.remove(t.expand(setOf(right))).first.transitions.isEmpty())
    }

    @Test fun transitionShrinksWithItsClip() {
        val e = edit(a, b)
        val (left, right) = e.of(a)[0].id to e.of(b)[0].id
        val t = e.setTransition(left, right, Transition(left = left, right = right, duration = 3 * SECOND)).trim(right, false, -5 * SECOND, sources)
        assertEquals(1, t.transitions.size)
        assertTrue(t.transitions[0].duration < t.clip(right)!!.length)
        assertEquals(t.clip(left)!!.end - t.transitions[0].duration, t.clip(right)!!.start)
        t.checkSync()
    }

    @Test fun pasteInsertsFootageButOverlaysALoneSound() {
        val e = edit(a, b)
        val (pasted, ids) = e.paste(e.copyItems(e.allIds, SECOND..3 * SECOND), 4 * SECOND)
        assertEquals(18 * SECOND, pasted.duration)
        assertEquals(4 * SECOND, pasted.interval(ids)!!.first)
        assertTrue(ids.none { it in e.allIds })
        pasted.checkSync()
        val over = e.paste(e.copyItems(setOf(e.sounds[0].id), null), 2 * SECOND).first
        assertEquals(e.clips, over.clips); assertEquals(3, over.sounds.size)
    }

    @Test fun movingOntoAnotherClipPutsItInFront() {
        val e = edit(a, b)
        val id = e.of(a)[0].id
        val m = e.move(e.expand(setOf(id)), 8 * SECOND)
        assertTrue(m.clip(id)!!.layer > m.of(b)[0].layer)
        assertEquals(0, m.tracks()[id]); assertEquals(1, m.tracks()[m.of(b)[0].id])
        assertEquals(1, m.rows().first[id])
        assertEquals(0L, e.move(e.allIds, -5 * SECOND).clips.minOf { it.start })
        assertEquals(e.allIds, e.neighbours(setOf(id), MoveScope.Right))
        assertEquals(e.expand(setOf(id)), e.neighbours(setOf(id), MoveScope.Left))
    }

    @Test fun overlaysAndBookmarksFollowTheFootage() {
        val e = edit(a, b).setOverlay("t", Overlay(text = "Hi"), 4 * SECOND..12 * SECOND).addBookmark(11 * SECOND)
        assertEquals(4 * SECOND..12 * SECOND, e.overlayRange("t"))
        val cut = e.removeRange(e.allIds, 1 * SECOND..3 * SECOND).first
        assertEquals(2 * SECOND..10 * SECOND, cut.overlayRange("t"))
        assertEquals(9 * SECOND, cut.timeOf(cut.bookmarks[0]))
        assertEquals(1, cut.overlaysAt(9 * SECOND).size); assertEquals(0, cut.overlaysAt(SECOND).size)
        assertNull(cut.setOverlay("t", null, null).overlayRange("t"))
    }

    @Test fun pausesAreCutFromEveryPiece() {
        val e = edit(a, b)
        val s = e.sounds.first { it.source == "A" }
        val ranges = pauseRanges(s, listOf(1.0 * SECOND..2.0 * SECOND, 5.0 * SECOND..7.0 * SECOND), SECOND / 10)
        val cut = e.removeRanges(ranges, e.allIds)
        assertEquals(16 * SECOND - 8 * SECOND / 10 - 18 * SECOND / 10, cut.duration)
        assertEquals(3, cut.of(a).size)
        cut.checkSync()
    }

    @Test fun fadesSurviveASplitOnlyAtTheOuterEdges() {
        val e = edit(a).editSounds(edit(a).allIds) { it }.let { x -> x.editSounds(x.allIds) { it.copy(fadeIn = SECOND, fadeOut = SECOND) } }
        val (l, r) = e.split(5 * SECOND).first.sounds
        assertEquals(listOf(SECOND, 0L, 0L, SECOND), listOf(l.fadeIn, l.fadeOut, r.fadeIn, r.fadeOut))
    }
}
