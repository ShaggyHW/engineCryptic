package com.projectx.store

import com.google.gson.JsonParser
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EntitlementsTest {
    private val now: Instant = Instant.parse("2026-01-01T12:00:00Z")
    private val nowNanos = TimeUnit.HOURS.toNanos(1000)
    private val second = TimeUnit.SECONDS.toNanos(1)

    private fun entitled(
        expiry: Instant? = null,
        trialEndNanos: Long? = null,
        lastAnsweredNanos: Long = nowNanos,
    ) = Entitlements.entitled(expiry, trialEndNanos, now, nowNanos, lastAnsweredNanos)

    @Test
    fun `access held until its expiry`() {
        assertTrue(entitled(expiry = now.plusSeconds(60)))
    }

    @Test
    fun `access ends at its expiry`() {
        assertFalse(entitled(expiry = now.minusSeconds(1)))
    }

    @Test
    fun `nothing owned means nothing runs`() {
        assertFalse(entitled())
    }

    @Test
    fun `paid access rides out an outage, because downtime is not a reason to take it away`() {
        // The store has not answered for an hour; the expiry is still in the future.
        assertTrue(entitled(expiry = now.plusSeconds(3600), lastAnsweredNanos = nowNanos - TimeUnit.HOURS.toNanos(1)))
    }

    @Test
    fun `a trial runs while the store keeps confirming it`() {
        assertTrue(entitled(trialEndNanos = nowNanos + 60 * second, lastAnsweredNanos = nowNanos - second))
    }

    @Test
    fun `a trial outlasts the five minutes between refreshes`() {
        assertTrue(
            entitled(
                trialEndNanos = nowNanos + 3600 * second,
                lastAnsweredNanos = nowNanos - 305 * second,
            ),
        )
    }

    @Test
    fun `a trial outlasts one dropped refresh`() {
        assertTrue(
            entitled(
                trialEndNanos = nowNanos + 3600 * second,
                lastAnsweredNanos = nowNanos - 605 * second,
            ),
        )
    }

    @Test
    fun `a trial ends once the store stops answering, so blocking us cannot extend it`() {
        assertFalse(
            entitled(
                trialEndNanos = nowNanos + 3600 * second,
                lastAnsweredNanos = nowNanos - 900 * second,
            ),
        )
    }

    @Test
    fun `a trial ends on time`() {
        assertFalse(entitled(trialEndNanos = nowNanos - second))
    }

    @Test
    fun `a trial is judged on the monotonic clock, so moving the machine clock back does not extend it`() {
        // `now` is dragged a year into the past; only the nano clock decides a trial.
        val lastYear = now.minusSeconds(365L * 24 * 3600)
        assertFalse(
            Entitlements.entitled(
                expiry = null,
                trialEndNanos = nowNanos - second,
                now = lastYear,
                nowNanos = nowNanos,
                lastAnsweredNanos = nowNanos,
            ),
        )
    }

    @Test
    fun `a trial outranks a subscription, being the stricter of the two`() {
        // Subscription good for an hour, trial already over and the store silent.
        assertFalse(
            entitled(
                expiry = now.plusSeconds(3600),
                trialEndNanos = nowNanos - second,
                lastAnsweredNanos = nowNanos,
            ),
        )
    }

    @Test
    fun `a script the store does not sell is never gated`() {
        assertFalse(Entitlements.isPaid("SomeCommunityScript"))
    }

    @Test
    fun `a developer-folder build is checked apart from the store listing it shares a name with`() {
        assertEquals("Telos", Entitlements.checkedName("Telos", local = false))
        val local = Entitlements.checkedName("Telos", local = true)
        assertTrue(local != "Telos" && ':' in local, "listing names never hold a colon")
        assertFalse(Entitlements.isPaid(local))
    }

    @Test
    fun `the remembered paid list survives a round trip`() {
        val names = setOf("RasialPlugin", "ExaltedQuarry")
        assertEquals(names, Entitlements.decodePaid(Entitlements.encodePaid(names)))
    }

    @Test
    fun `nothing paid is remembered as nothing, not as one nameless script`() {
        assertEquals(emptySet(), Entitlements.decodePaid(Entitlements.encodePaid(emptySet())))
    }

    private fun gated(entry: String) = Entitlements.requiresSubscription(JsonParser.parseString(entry).asJsonObject)

    @Test
    fun `a free store script needs a subscription like a paid one`() {
        assertTrue(gated("""{"internalName":"HarvestHollow","paid":false,"free":true,"requiresSubscription":true}"""))
    }

    @Test
    fun `a store that only marks what it sells still has those gated`() {
        assertTrue(gated("""{"internalName":"GatesOfElidinis","paid":true}"""))
    }

    @Test
    fun `a script the store does not ask a subscription for runs freely`() {
        assertFalse(gated("""{"internalName":"SomePlugin","paid":false}"""))
        assertFalse(gated("""{"internalName":"SomePlugin","paid":false,"requiresSubscription":null}"""))
    }

    private fun prices(entry: String) = Entitlements.pricesOf(JsonParser.parseString(entry).asJsonObject)

    @Test
    fun `prices are read as the store quotes them, sale included`() {
        val quoted = prices("""{"prices":{"week":90,"fortnight":160,"month":300},"salePercent":25}""")
        assertEquals(StorePrices(90, 160, 300, 25), quoted)
        assertEquals("From 90 X Tokens (25% off)", quoted!!.summary(free = false))
    }

    @Test
    fun `a free script is quoted as free whatever its tiers say`() {
        assertEquals("Free", prices("""{"prices":{"week":0,"fortnight":0,"month":0}}""")!!.summary(free = true))
    }

    @Test
    fun `a store that sends no prices quotes none rather than zero`() {
        assertEquals(null, prices("""{"internalName":"Old"}"""))
    }

    @Test
    fun `a refused sign-in is reported as one, not as the store being down`() {
        assertEquals(Entitlements.Check.SIGN_IN_REJECTED, Entitlements.checkFor(401))
        assertEquals(Entitlements.Check.SIGN_IN_REJECTED, Entitlements.checkFor(403))
    }

    @Test
    fun `a store that answers badly is still treated as unreachable`() {
        assertEquals(Entitlements.Check.UNREACHABLE, Entitlements.checkFor(502))
        assertEquals(Entitlements.Check.UNREACHABLE, Entitlements.checkFor(429))
        assertEquals(Entitlements.Check.ANSWERED, Entitlements.checkFor(200))
    }

    @Test
    fun `a refused sign-in tells the player to sign in again rather than to wait`() {
        val message = Entitlements.refusal("GatesOfElidinis", Entitlements.Check.SIGN_IN_REJECTED)
        assertTrue("sign out and back in" in message.lowercase())
        assertFalse("could not be reached" in message)
    }

    private fun entry(json: String) = JsonParser.parseString(json).asJsonObject

    @Test
    fun `a per-instance entitlement is read as one`() {
        assertTrue(Entitlements.perInstanceIn(entry("""{"internalName":"Telos","expiresAt":"2026-12-01T00:00:00Z","perInstance":true,"seats":3}""")))
    }

    @Test
    fun `an entitlement from a store without seats is per account`() {
        assertFalse(Entitlements.perInstanceIn(entry("""{"internalName":"Gates","expiresAt":"2026-12-01T00:00:00Z"}""")))
    }
}
