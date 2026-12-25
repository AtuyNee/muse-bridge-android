package io.github.atuynee.musebridge.engine

import io.github.atuynee.musebridge.engine.HandleTouch.Out
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Edge handle drag/tap/long-press state and the two-tap Finish guard (pure). */
class HandleTouchTest {
    private val slop = 10f

    @Test fun tapOpensOnlyWithoutMovement() {
        val t = HandleTouch(slop)
        t.down(500f, 800f)
        assertEquals(Out.NONE, t.move(504f, 803f))
        assertEquals(Out.TAP, t.up(504f, 803f))
        assertEquals(Out.NONE, t.up(504f, 803f)) // a gesture ends exactly once
    }

    @Test fun dragAcrossTheScreenAndVerticallyIsADragNeverATapOrLongPress() {
        val t = HandleTouch(slop)
        t.down(1060f, 800f)
        assertEquals(Out.DRAG_START, t.move(1000f, 760f))
        assertTrue(t.dragging)
        assertEquals(Out.DRAG_MOVE, t.move(300f, 400f))
        assertEquals(Out.DRAG_MOVE, t.move(20f, 300f))
        assertEquals(-500f, t.dy(300f), 0.01f)
        // The long-press timer firing late (main thread busy) must not open the escape menu mid-drag.
        assertEquals(Out.NONE, t.longPress())
        // Release far outside the tab (other side of the screen): still the end of a drag, not a tap.
        assertEquals(Out.DRAG_END, t.up(20f, 300f))
        // Released: redraws and the policy hide are no longer held back.
        assertFalse(t.dragging)
    }

    @Test fun cancelledDragStillEndsAsADrag() {
        val t = HandleTouch(slop)
        t.down(1060f, 800f)
        t.move(900f, 800f)
        assertEquals(Out.DRAG_END, t.cancel())
        assertFalse(t.dragging)
        assertEquals(Out.NONE, t.cancel())
        // A cancelled tap does nothing at all.
        t.down(1060f, 800f)
        assertEquals(Out.NONE, t.cancel())
        assertEquals(Out.NONE, t.up(1060f, 800f))
    }

    @Test fun longPressThenReleaseKeepsTheMenuAndLongPressThenDragIsADrag() {
        val t = HandleTouch(slop)
        t.down(1060f, 800f)
        assertEquals(Out.LONG_PRESS, t.longPress())
        assertEquals(Out.NONE, t.longPress()) // once per gesture
        assertEquals(Out.NONE, t.up(1060f, 800f)) // releasing must not toggle the menu closed or tap
        // Hold, menu opens, then the finger moves: becomes a drag (the controller closes the menu).
        t.down(1060f, 800f)
        t.longPress()
        assertEquals(Out.DRAG_START, t.move(1060f, 700f))
        assertEquals(Out.DRAG_END, t.up(400f, 650f))
        // Timer after release: ignored.
        assertEquals(Out.NONE, t.longPress())
    }

    @Test fun tapAfterADragIsAFreshTap() {
        val t = HandleTouch(slop)
        t.down(1060f, 800f); t.move(500f, 800f); t.up(40f, 800f)
        t.down(40f, 800f)
        assertFalse(t.dragging)
        assertEquals(Out.TAP, t.up(41f, 801f))
    }

    @Test fun releaseSnapsToTheNearerEdgeAndClampsY() {
        val w = 1080; val h = 2400; val hp = 216; val top = 144; val bottom = 360
        assertEquals(Edge.LEFT, HandleTouch.release(100, w, 800, hp, h, top, bottom).first)
        assertEquals(Edge.RIGHT, HandleTouch.release(1000, w, 800, hp, h, top, bottom).first)
        // Released beyond the screen (raw x outside, e.g. edge gesture area): still a valid edge.
        assertEquals(Edge.LEFT, HandleTouch.release(-40, w, 800, hp, h, top, bottom).first)
        assertEquals(Edge.RIGHT, HandleTouch.release(5000, w, 800, hp, h, top, bottom).first)
        // y dragged above the top or into the gesture area: saved inside the usable band.
        assertEquals(top, HandleTouch.release(500, w, -300, hp, h, top, bottom).second)
        val floor = h - bottom - hp - 8
        assertEquals(floor, HandleTouch.release(500, w, 5000, hp, h, top, bottom).second)
        assertEquals(900, HandleTouch.release(500, w, 900, hp, h, top, bottom).second)
    }

    @Test fun finishNeedsTwoDeliberateTaps() {
        val opened = 10_000L
        // Right after the rail opened (e.g. the long-press menu appearing under a finger): ignored.
        assertEquals(FinishGuard.Step.IGNORED, FinishGuard.tap(null, opened, opened + 100))
        // First tap arms only.
        assertEquals(FinishGuard.Step.ARMED, FinishGuard.tap(null, opened, opened + 1_000))
        assertTrue(FinishGuard.armed(opened + 1_000, opened + 2_000))
        // A bounced double tap is ignored, a deliberate second tap finishes.
        assertEquals(FinishGuard.Step.IGNORED, FinishGuard.tap(opened + 1_000, opened, opened + 1_100))
        assertEquals(FinishGuard.Step.FINISH, FinishGuard.tap(opened + 1_000, opened, opened + 1_800))
        // Too late: it re-arms instead of finishing.
        assertEquals(FinishGuard.Step.ARMED, FinishGuard.tap(opened + 1_000, opened, opened + 1_000 + FinishGuard.CONFIRM_MS + 1))
        assertFalse(FinishGuard.armed(opened + 1_000, opened + 1_000 + FinishGuard.CONFIRM_MS + 1))
        assertFalse(FinishGuard.armed(null, opened))
    }

    @Test fun finishConfirmLabelIsTranslated() {
        for (lang in Lang.entries) assertTrue("$lang", I18n.has(lang, "rail.finish_confirm"))
    }
}
