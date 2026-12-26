package com.thelightphone.sdk

import android.content.Context
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.thelightphone.sdk.shared.LightServerPushCredentials
import kotlin.time.Instant
import kotlinx.coroutines.flow.map
import org.unifiedpush.android.connector.data.PushEndpoint

private val endpointKey = stringPreferencesKey("PUSH_ENDPOINT")
private val registrationDateKey = longPreferencesKey("PUSH_REGISTRATION")
private val pubKeyKey = stringPreferencesKey("PUSH_PUBKEY")
private val authKey = stringPreferencesKey("PUSH_AUTH")

class LightPushManager(private val context: Context) {
    private val dataStore by lazy { context.dataStore }

    val pushCredentialsFlow
        get() = dataStore.data.map { it.readPushCredentials() }

    suspend fun updatePushCredentials(pushEndpoint: PushEndpoint) {
        val keys = pushEndpoint.pubKeySet
        dataStore.edit { prefs ->
            prefs.storePushCredentials(
                url = pushEndpoint.url,
                pubKey = keys?.pubKey,
                auth = keys?.auth,
                nowMs = System.currentTimeMillis(),
            )
        }
    }

    suspend fun clearPushCredentials() {
        dataStore.edit { prefs -> prefs.clearPushCredentials() }
    }
}

internal fun Preferences.readPushCredentials(): LightServerPushCredentials? {
    val endpoint = this[endpointKey] ?: return null
    val registrationDate = this[registrationDateKey]
        ?.run { Instant.fromEpochMilliseconds(this) }
        ?: return null
    return LightServerPushCredentials(
        pushEndpoint = endpoint,
        pushRegistrationDate = registrationDate,
        pubKey = this[pubKeyKey],
        auth = this[authKey],
    )
}

internal fun MutablePreferences.storePushCredentials(
    url: String,
    pubKey: String?,
    auth: String?,
    nowMs: Long,
) {
    this[endpointKey] = url
    this[registrationDateKey] = nowMs
    if (pubKey != null) this[pubKeyKey] = pubKey else remove(pubKeyKey)
    if (auth != null) this[authKey] = auth else remove(authKey)
}

internal fun MutablePreferences.clearPushCredentials() {
    remove(endpointKey)
    remove(registrationDateKey)
    remove(pubKeyKey)
    remove(authKey)
}
