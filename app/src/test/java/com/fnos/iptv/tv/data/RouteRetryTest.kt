package com.fnos.iptv.tv.data

import org.junit.Assert.assertEquals
import org.junit.Test

/** Pure JVM tests for the route retry selection used by LiveSources. */
class RouteRetryTest {

    @Test
    fun `prefers untried routes and falls back to all when exhausted`() {
        val routes = listOf("a", "b", "c")
        assertEquals(routes, untriedOrRetry(routes, emptySet()))
        assertEquals(listOf("c"), untriedOrRetry(routes, setOf("a", "b")))
        // A single-route channel must remain retryable after everything was attempted.
        assertEquals(routes, untriedOrRetry(routes, setOf("a", "b", "c")))
    }
}