package com.projectx.traversal.nodes

import com.projectx.script.api.Area
import com.projectx.traversal.hops.HopKnowledge
import com.projectx.traversal.hops.HopLearning
import com.projectx.traversal.hops.HopMap
import com.projectx.traversal.hops.ScheduleStore
import com.projectx.traversal.local.CollisionHopMap
import com.projectx.traversal.local.LiveMapFixture
import com.projectx.traversal.local.LiveMapFixture.Companion.t
import com.projectx.traversal.local.LocalNav
import world.gregs.voidps.type.Direction
import world.gregs.voidps.type.Tile
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Escape as a hop, the arrival area as the walk's end, and the rules around them, on a synthetic live map. */
class EscapeHopsTest {

    @BeforeTest
    fun setUp() {
        LocalNav.resetForTests()
        HopLearning.installForTests(null, null)
        HopKnowledge.installForTests(null, null)
        ScheduleStore.installForTests(emptyMap(), emptyMap())
        HopMap.installForTests(CollisionHopMap)
        HopRules.arrivalArea = null
    }

    @AfterTest
    fun tearDown() {
        HopRules.arrivalArea = null
        HopKnowledge.installForTests(null, null)
        ScheduleStore.installForTests(null, null)
        HopMap.installForTests(null)
        LiveMapFixture.uninstall()
        LocalNav.resetForTests()
    }

    private fun line(xs: IntProgression, y: Int) = xs.map { t(it, y) }

    @Test
    fun `an escape moves 7 tiles straight and stops at a wall`() {
        val walled = LiveMapFixture()
        for (y in 80..120) walled.wallEast(100, y, projectile = false)
        walled.install()
        assertEquals(t(97, 100), MovePrediction.escapeLanding(t(90, 100), Direction.EAST))
        assertEquals(t(100, 100), MovePrediction.escapeLanding(t(96, 100), Direction.EAST))
    }

    @Test
    fun `a free escape goes on when the player faces away, and a turned one is clicked from the tile behind`() {
        LiveMapFixture().install()
        val route = line(20..80, 100)
        val at = t(20, 100)
        val p = RouteProgress.of(route, 0, at)
        val free = assertNotNull(EscapeRules.judgeEscape(route, 0, p, listOf(at), listOf(Direction.EAST), null, "facing W"))
        assertEquals(t(27, 100), free.landing)
        assertEquals(7, free.gain)
        assertTrue(free.clears())
        assertFalse(assertNotNull(EscapeRules.judgeEscape(route, 0, p, listOf(at), listOf(Direction.WEST), null, "facing E")).clears())

        val turned = assertNotNull(EscapeRules.turnedEscape(route, 0, at, p, null))
        assertEquals(Direction.EAST, turned.way)
        assertEquals(t(19, 100), turned.click)
        assertEquals(t(27, 100), turned.landing)
        assertEquals(7, turned.gain)

        val running = assertNotNull(EscapeRules.turnedEscape(route, 0, at, p, listOf(at, t(21, 100), t(22, 100))))
        assertEquals(listOf(Direction.EAST, Direction.EAST, Direction.EAST), running.ways)
        assertEquals(listOf(t(27, 100), t(28, 100), t(29, 100)), running.landings)
        assertEquals(7, running.gain)
    }

    @Test
    fun `on Escape's last charge the turn waits for the step back and loses its tick`() {
        LiveMapFixture().install()
        val diagonal = (0..60).map { t(20 + it, 40 + it) }
        val on = t(30, 50)
        val p = RouteProgress.of(diagonal, 10, on)
        val fires = listOf(on, t(31, 51), t(32, 52))
        val same = assertNotNull(EscapeRules.turnedEscape(diagonal, 10, on, p, fires, delay = false))
        assertFalse(same.delayed)
        assertEquals(7, same.gain)
        val delayed = assertNotNull(EscapeRules.turnedEscape(diagonal, 10, on, p, fires, delay = true))
        assertTrue(delayed.delayed)
        assertEquals(t(29, 49), delayed.click)
        assertEquals(t(36, 56), delayed.landing)
        assertEquals(4, delayed.gain)
        assertTrue(delayed.clears())
    }

    @Test
    fun `the quick turn clicks straight back and fires from here or up to a tick back`() {
        LiveMapFixture().install()
        val route = line(20..80, 100)
        val quick = assertNotNull(EscapeRules.quickEscape(route, 0, t(30, 100), RouteProgress.of(route, 10, t(30, 100))))
        assertTrue(quick.quick)
        assertEquals(Direction.EAST, quick.way)
        assertEquals(t(24, 100), quick.click)
        assertEquals(listOf(t(37, 100), t(36, 100), t(35, 100)), quick.landings)
        assertEquals(5, quick.gain)
        assertTrue(quick.clears())
    }

    @Test
    fun `no straight escape east when the step behind is walled off`() {
        LiveMapFixture().wallEast(19, 100, projectile = false).install()
        val route = line(20..80, 100)
        val at = t(20, 100)
        val none = EscapeRules.turnedEscape(route, 0, at, RouteProgress.of(route, 0, at), null)
        assertTrue(none == null || none.way != Direction.EAST && none.gain < 7)
    }

    @Test
    fun `an escape by the walk's end takes the end need`() {
        LiveMapFixture().install()
        val route = line(20..80, 100)
        assertEquals(HopRules.SURGE_END_MIN_GAIN, EscapeRules.escapeNeed(route.subList(0, 10), 0, t(27, 100)))
        assertEquals(EscapeRules.ESCAPE_MIN_GAIN, EscapeRules.escapeNeed(route, 0, t(27, 100)))
    }

    @Test
    fun `facings, cooldowns, charges and timings`() {
        assertEquals(Direction.NORTH_WEST, HopRules.snap8(330, EscapeRules.ESCAPE_FACING_TOLERANCE_DEG))
        assertNull(HopRules.snap8(330))
        assertNull(HopRules.snap8(-1, EscapeRules.ESCAPE_FACING_TOLERANCE_DEG))

        val turnedTolerance = EscapeRules.TURNED_FACING_TOLERANCE_DEG
        assertTrue(EscapeRules.facesWithin(200, Direction.SOUTH, turnedTolerance))
        assertTrue(EscapeRules.facesWithin(350, Direction.NORTH, turnedTolerance))
        assertFalse(EscapeRules.facesWithin(135, Direction.SOUTH, turnedTolerance))
        assertFalse(EscapeRules.facesWithin(-1, Direction.SOUTH, turnedTolerance))

        assertEquals(10_000 + 1_200 + EscapeRules.GCD_MARGIN_MS, EscapeRules.sharedGcdEnd(10_100, 100))
        assertEquals(10_600 + 1_200 + EscapeRules.GCD_MARGIN_MS, EscapeRules.sharedGcdEnd(10_500, 500))
        assertEquals(11_800, EscapeRules.sharedGcdEnd(10_000, -1))

        assertEquals(5, EscapeRules.spareNeed(8, SurgeCharges.Hop.SURGE, 2))
        assertEquals(8, EscapeRules.spareNeed(8, SurgeCharges.Hop.SURGE, 1))
        assertEquals(8, EscapeRules.spareNeed(8, SurgeCharges.Hop.SURGE, -1))
        assertEquals(4, EscapeRules.spareNeed(4, SurgeCharges.Hop.SURGE, 2))
        assertEquals(4, EscapeRules.spareNeed(6, SurgeCharges.Hop.ESCAPE, 2))

        assertTrue(EscapeRules.diveFacesBack(11_200, 10_000))
        assertTrue(EscapeRules.diveFacesBack(11_800, 10_000))
        assertTrue(EscapeRules.diveFacesBack(12_290, 10_000))
        assertTrue(EscapeRules.diveFacesBack(14_500, 10_000))
        assertFalse(EscapeRules.diveFacesBack(15_400, 10_000))
        assertFalse(EscapeRules.diveFacesBack(12_400, 0))

        assertTrue(EscapeRules.afterEscapeFacing(11_300, 10_000))
        assertTrue(EscapeRules.afterEscapeFacing(14_480, 10_000))
        assertTrue(EscapeRules.afterEscapeFacing(17_300, 10_000))
        assertFalse(EscapeRules.afterEscapeFacing(18_400, 10_000))
        assertFalse(EscapeRules.afterEscapeFacing(12_000, 0))
        assertTrue(EscapeRules.afterBackDiveFacing(15_400, 13_000, 10_000))
        assertFalse(EscapeRules.afterBackDiveFacing(16_500, 13_000, 10_000))
        assertFalse(EscapeRules.afterBackDiveFacing(17_000, 16_000, 10_000))

        assertEquals(HopRules.SURGE_MIN_GAIN, EscapeRules.surgeFirstNeed(1, false))
        assertEquals(EscapeRules.SPARE_SURGE_MIN_GAIN, EscapeRules.surgeFirstNeed(2, false))
        assertEquals(HopRules.SURGE_MIN_GAIN - 2, EscapeRules.surgeFirstNeed(1, true))

        assertEquals(0, EscapeRules.walkOnAt(10_200, 200, false))
        assertEquals(10_000 + 1_200 + EscapeRules.WALK_ON_NEXT_TICK_MS, EscapeRules.walkOnAt(10_510, 510, false))
        assertEquals(10_600 + EscapeRules.WALK_ON_NEXT_TICK_MS, EscapeRules.walkOnAt(10_200, 200, true))
        assertEquals(11_200 + EscapeRules.WALK_ON_NEXT_TICK_MS, EscapeRules.walkOnAt(10_510, 510, true))

        assertTrue(EscapeRules.isTakeOff(Tile.of(2528, 3321, 0), Tile.of(2539, 3306, 0)))
        assertTrue(EscapeRules.isTakeOff(Tile.of(3288, 2801, 0), Tile.of(3288, 2801, 1)))
        assertFalse(EscapeRules.isTakeOff(Tile.of(3288, 2801, 0), Tile.of(3289, 2801, 0)))
        assertFalse(EscapeRules.isTakeOff(Tile.of(100, 100, 0), Tile.of(108, 92, 0)))
    }

    @Test
    fun `the walk on after a hop stays within the walk click's reach`() {
        val route = (2789 downTo 2730).map { Tile.of(it, 3613, 0) }
        val far = RoutePicks.Pick(route[45], 45, 7, onRoute = true, atEnd = false)
        val near = assertNotNull(RoutePicks.withinClickReach(route, far, Tile.of(2789, 3613, 0)))
        assertEquals(40, near.index)
        assertEquals(Tile.of(2749, 3613, 0), near.tile)
        assertSame(far, RoutePicks.withinClickReach(route, far, Tile.of(2782, 3613, 0)))
    }

    @Test
    fun `a landing anywhere in the arrival area is the walk's end`() {
        LiveMapFixture().block(35, 100).install()
        val route = line(20..34, 100) + t(35, 101) + line(36..40, 100)
        val area = Area.Rectangular(t(40, 100), t(42, 102))
        val inside = t(42, 102)
        val from = t(30, 100)
        val at = route.indexOf(from)

        assertEquals(2, HopRules.endSteps(route, inside))
        val before = HopRules.pickDive(route, at, from, RouteProgress.of(route, at, from), listOf(from))

        HopRules.arrivalArea = area
        assertEquals(0, HopRules.endSteps(route, inside))
        assertEquals(2, HopRules.endSteps(route, t(38, 100)))
        val p = RouteProgress.of(route, at, from)
        assertEquals(10, p.gain(from, inside))
        val pick = HopRules.pickDive(route, at, from, p, listOf(from))
        val landing = assertNotNull(pick.landing)
        assertTrue(area.contains(landing))
        assertEquals(10, pick.gain)
        assertTrue(before.landing == null || !area.contains(before.landing!!))

        val elsewhere = route + t(41, 99)
        assertTrue(HopRules.endSteps(elsewhere, inside) > 0)

        val beside = t(44, 102)
        val click = assertNotNull(RoutePicks.choose(route, beside, 20, 0)?.tile)
        assertTrue(area.contains(click))
        assertEquals(2, LocalNav.distance(beside, click, 10))
        val early = assertNotNull(RoutePicks.choose(route, from, 20, 0)?.tile)
        assertTrue(early in route || area.contains(early))

        HopRules.arrivalArea = null
        assertEquals(t(40, 100), RoutePicks.choose(route, beside, 20, 0)?.tile)
    }

    @Test
    fun `the walk's last click goes to the area tile nearest by walking`() {
        LiveMapFixture().block(51, 62).block(52, 62).block(50, 61).block(52, 61).block(49, 62).install()
        val area = Area.Rectangular(t(50, 60), t(52, 62))
        val end = t(50, 62)
        val field = assertNotNull(LocalNav.field(t(50, 59), TileExactNode.AREA_CLICK_DEPTH))
        assertEquals(t(50, 60), TileExactNode.nearestByWalk(end, area, field))
        assertTrue(field.distanceTo(end) > 1)
        val fromNorth = assertNotNull(LocalNav.field(t(50, 64), TileExactNode.AREA_CLICK_DEPTH))
        assertEquals(end, TileExactNode.nearestByWalk(end, area, fromNorth))
    }

    @Test
    fun `a goal area's distances are one search from all its tiles`() {
        LiveMapFixture().install()
        val starts = listOf(t(50, 50), t(60, 50))
        val field = assertNotNull(LocalNav.field(starts, 40))
        assertEquals(0, field.distanceTo(t(50, 50)))
        assertEquals(0, field.distanceTo(t(60, 50)))
        assertEquals(5, field.distanceTo(t(55, 50)))
        assertEquals(3, field.distanceTo(t(63, 50)))
        assertSame(field, LocalNav.field(starts, 40))
    }
}
