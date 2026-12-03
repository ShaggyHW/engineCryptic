package com.projectx.script.api

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NotificationThrottleTest {
    private var now = 1_000_000L
    private val throttle = NotificationThrottle(clock = { now }, perMinute = 3, repeatAfterMillis = 300_000)
    private val script = Any()

    @Test
    fun `the same message is held back until five minutes have passed`() {
        assertTrue(throttle.allow(script, "Rare drop"))
        now += 299_000
        assertFalse(throttle.allow(script, "Rare drop"))
        now += 1_000
        assertTrue(throttle.allow(script, "Rare drop"))
    }

    @Test
    fun `a script sends at most its quota in any minute`() {
        assertTrue(throttle.allow(script, "a"))
        assertTrue(throttle.allow(script, "b"))
        assertTrue(throttle.allow(script, "c"))
        assertFalse(throttle.allow(script, "d"))
        now += 60_000
        assertTrue(throttle.allow(script, "d"))
    }

    @Test
    fun `one script's quota does not hold back another`() {
        repeat(3) { assertTrue(throttle.allow(script, "m$it")) }
        assertTrue(throttle.allow(Any(), "m0"))
    }

    @Test
    fun `a held back message does not count against the quota`() {
        assertTrue(throttle.allow(script, "same"))
        repeat(5) { assertFalse(throttle.allow(script, "same")) }
        assertTrue(throttle.allow(script, "other"))
        assertTrue(throttle.allow(script, "third"))
    }
}
