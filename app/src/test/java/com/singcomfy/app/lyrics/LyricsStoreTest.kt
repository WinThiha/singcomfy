package com.singcomfy.app.lyrics

import org.junit.Assert.assertEquals
import org.junit.Test

class LyricsStoreTest {
    @Test
    fun respectsRetryAfterSecondsAndHttpDates() {
        assertEquals(47_000L, LyricsStore.retryAt("45", 2_000L))
        assertEquals(90_000L, LyricsStore.retryAt("Thu, 01 Jan 1970 00:01:30 GMT", 2_000L))
    }

    @Test
    fun backsOffWhenTheServiceDoesNotSupplyAValidDelay() {
        for (value in listOf(null, "", "-1", "invalid", Long.MAX_VALUE.toString())) {
            assertEquals(62_000L, LyricsStore.retryAt(value, 2_000L))
        }
    }
}
