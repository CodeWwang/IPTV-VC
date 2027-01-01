package com.fnos.iptv.tv.crypto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Property tests for the ported cKey generator. The output embeds random salt and padding,
 * so only structural invariants are asserted here (deterministic parity checks would need
 * the reference implementation's fixed RNG).
 */
class CKeyManagerTest {

    private val ckeyPattern = Regex("^--01[0-9A-Za-z_-]+$")

    @Test
    fun `generates well-formed cKey with overridden guid`() {
        val result = CKeyManager().generate(
            "cnlid-123",
            timestampSeconds = 1_700_000_000L,
            guidOverride = "a".repeat(32)
        )
        assertEquals("a".repeat(32), result.guid)
        assertEquals(1_700_000_000L, result.timestamp)
        assertTrue(ckeyPattern.matches(result.cKey))
    }

    @Test
    fun `default guid is 32 lowercase hex chars`() {
        val result = CKeyManager().generate("cnlid-1")
        assertTrue(result.guid.matches(Regex("^[0-9a-f]{32}$")))
        assertTrue(ckeyPattern.matches(result.cKey))
    }

    @Test
    fun `cKey differs between runs due to random padding`() {
        val a = CKeyManager().generate("x", guidOverride = "b".repeat(32))
        val b = CKeyManager().generate("x", guidOverride = "b".repeat(32))
        assertNotEquals(a.cKey, b.cKey)
    }
}