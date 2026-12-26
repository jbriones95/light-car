package com.thelightphone.sdk.car

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class LightCarAppStateTest {

    @Test
    fun `a map image within the limit is kept unchanged`() {
        val image = ByteArray(64) { it.toByte() }
        val state = LightCarAppState(mapImage = image, mapRevision = 3)

        assertSame(state, state.withBoundedMapImage(maxBytes = 64))
    }

    @Test
    fun `an oversized map image is dropped and reported`() {
        val state = LightCarAppState(
            ready = true,
            title = "Map",
            mapImage = ByteArray(65),
            mapRevision = 4,
        )

        val bounded = state.withBoundedMapImage(maxBytes = 64)

        assertNull(bounded.mapImage)
        assertEquals("Map", bounded.title)
        assertEquals(4, bounded.mapRevision)
        assertTrue(bounded.error.contains("65 bytes"))
        assertTrue(bounded.error.contains("limit is 64"))
    }

    @Test
    fun `an oversized map image keeps an existing error`() {
        val state = LightCarAppState(
            error = "No route",
            mapImage = ByteArray(LightCarProtocol.MAX_MAP_IMAGE_BYTES + 1),
            mapRevision = 1,
        )

        val bounded = state.withBoundedMapImage()

        assertNull(bounded.mapImage)
        assertTrue(bounded.error.startsWith("No route; "))
        assertTrue(bounded.error.contains("limit is ${LightCarProtocol.MAX_MAP_IMAGE_BYTES}"))
    }

    @Test
    fun `a state without a map image is returned unchanged`() {
        val state = LightCarAppState(title = "Music")
        assertSame(state, state.withBoundedMapImage())
    }
}
