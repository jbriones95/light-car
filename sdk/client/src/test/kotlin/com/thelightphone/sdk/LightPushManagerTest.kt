package com.thelightphone.sdk

import androidx.datastore.preferences.core.mutablePreferencesOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class LightPushManagerTest {
    @Test
    fun `endpoint and public key set round-trip through preferences`() {
        val prefs = mutablePreferencesOf()
        prefs.storePushCredentials(
            url = "https://push.example/abc",
            pubKey = "pub-key",
            auth = "auth-secret",
            nowMs = 1_767_355_440_000L,
        )

        val credentials = assertNotNull(prefs.readPushCredentials())

        assertEquals("https://push.example/abc", credentials.pushEndpoint)
        assertEquals("pub-key", credentials.pubKey)
        assertEquals("auth-secret", credentials.auth)
        assertEquals(1_767_355_440_000L, credentials.pushRegistrationDate.toEpochMilliseconds())
    }

    @Test
    fun `clearing removes the endpoint and keys`() {
        val prefs = mutablePreferencesOf()
        prefs.storePushCredentials("https://push.example/abc", "pub", "auth", 1L)

        prefs.clearPushCredentials()

        assertNull(prefs.readPushCredentials())
    }

    @Test
    fun `a missing public key set stays absent`() {
        val prefs = mutablePreferencesOf()
        prefs.storePushCredentials("https://push.example/abc", null, null, 1L)

        val credentials = assertNotNull(prefs.readPushCredentials())

        assertNull(credentials.pubKey)
        assertNull(credentials.auth)
    }
}
