package com.sobbify.filmforge

import com.sobbify.filmforge.framer.AutoZoom
import com.sobbify.filmforge.framer.Teaching
import com.sobbify.filmforge.framer.Box
import com.sobbify.filmforge.framer.Coach
import com.sobbify.filmforge.framer.Composer
import com.sobbify.filmforge.framer.Kind
import com.sobbify.filmforge.framer.Look
import com.sobbify.filmforge.framer.Scene
import com.sobbify.filmforge.framer.Subject
import com.sobbify.filmforge.framer.Topic
import com.sobbify.filmforge.framer.Upright
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FramerTest {
    private fun person(box: Box, facing: Float = 0f) =
        Subject(box, Kind.PERSON, "person", 0.9f, Box(box.cx - 0.05f, box.top, box.cx + 0.05f, box.top + 0.1f), facing)

    private fun scene(subject: Subject?, roll: Float? = 0f, look: Look = Look()) =
        Scene(subject, emptyList(), look, emptyList(), roll, 0.75f)

    private fun topics(scene: Scene) = Composer.advise(scene).tips.map { it.topic }

    @Test
    fun smallTiltIsFlaggedButABoldOneIsNot() {
        assertTrue(Topic.LEVEL in topics(scene(null, roll = 4f)))
        assertFalse(Topic.LEVEL in topics(scene(null, roll = 25f)))
        assertFalse(Topic.LEVEL in topics(scene(null, roll = null)))
    }

    @Test
    fun emptySpaceAboveAHeadAndBesideAGazeAreNoticed() {
        assertTrue(Topic.HEADROOM in topics(scene(person(Box(0.35f, 0.5f, 0.65f, 1f)))))
        val looking = person(Box(0.62f, 0.15f, 0.92f, 1f), facing = 0.8f)
        assertTrue(Topic.LOOK_ROOM in topics(scene(looking)))
        assertFalse(Topic.LOOK_ROOM in topics(scene(person(Box(0.08f, 0.15f, 0.38f, 1f), facing = 0.8f))))
    }

    @Test
    fun aSymmetricalSceneIsNotPushedOffCentre() {
        val centred = person(Box(0.38f, 0.2f, 0.62f, 0.9f))
        assertFalse(Topic.PLACEMENT in topics(scene(centred, look = Look(symmetry = 0.9f))))
    }

    @Test
    fun aSuggestedFrameKeepsTheSubject() {
        val subject = person(Box(0.4f, 0.55f, 0.6f, 0.95f))
        val crop = Composer.advise(scene(subject)).framing!!.crop
        assertTrue(subject.box.overlap(crop) > 0.97f * subject.box.area)
    }

    @Test
    fun aTipWaitsBeforeShowingAndCreditsTheFix() {
        val coach = Coach()
        val tips = Composer.advise(scene(null, roll = 4f)).tips
        coach.update(tips, 0)
        assertNull(coach.current)
        coach.update(tips, 1300)
        assertEquals(Topic.LEVEL, coach.current?.topic)
        coach.update(emptyList(), 3000)
        assertTrue(coach.update(emptyList(), 4300))
        assertEquals(1, coach.progress.solved[Topic.LEVEL])
    }

    @Test
    fun autoZoomGrowsASmallSubjectButKeepsItInside() {
        val small = scene(person(Box(0.42f, 0.4f, 0.58f, 0.65f)))
        val zoom = AutoZoom.target(small, 1f, 8f)!!
        assertTrue(zoom > 1.5f && zoom <= AutoZoom.LIMIT)
        val after = AutoZoom.rescale(small.subject!!.box, zoom)
        assertTrue(after.top > 0f && after.bottom < 1f)
        assertNull(AutoZoom.target(scene(person(Box(0.02f, 0.4f, 0.18f, 0.65f))), 1f, 8f))
        assertNull(AutoZoom.target(scene(person(Box(0.3f, 0.1f, 0.7f, 0.85f))), 1f, 8f))
    }

    @Test
    fun autoZoomBacksOffWhenTheSubjectOverflows() {
        assertTrue(AutoZoom.target(scene(person(Box(0f, 0.02f, 1f, 1f))), 2f, 8f)!! < 2f)
    }

    @Test
    fun aTidyShotScoresHigherAndCountsAsPractice() {
        val good = scene(person(Box(0.2f, 0.28f, 0.47f, 1f)))
        val tilted = good.copy(roll = 5f)
        assertTrue(Teaching.review(good).score > Teaching.review(tilted).score)
        assertTrue(Teaching.passes(Topic.PLACEMENT, good))
        assertFalse(Teaching.passes(Topic.LEVEL, tilted))
    }

    @Test
    fun theTrendNeedsAFewShotsAndSpotsProgress() {
        assertNull(Teaching.trend(listOf(50, 60)))
        assertTrue(Teaching.trend(listOf(50, 55, 80, 90))!!.contains("improving"))
    }

    @Test
    fun aSuggestedFrameKeepsTheWholeGroup() {
        val one = person(Box(0.12f, 0.4f, 0.34f, 0.9f))
        val two = person(Box(0.6f, 0.42f, 0.82f, 0.9f))
        val crop = Composer.frame(scene(one).copy(others = listOf(two)), 1f)!!.crop
        for (p in listOf(one, two)) assertTrue(p.box.overlap(crop) > 0.95f * p.box.area)
    }

    @Test
    fun turningThePhoneRoundTrips() {
        for (degrees in listOf(0, 90, 180, 270)) {
            val (x, y) = Upright.fromView(0.2f, 0.7f, degrees)
            assertEquals(0.2f, Upright.toViewX(x, y, degrees), 1e-5f)
            assertEquals(0.7f, Upright.toViewY(x, y, degrees), 1e-5f)
        }
    }
}
