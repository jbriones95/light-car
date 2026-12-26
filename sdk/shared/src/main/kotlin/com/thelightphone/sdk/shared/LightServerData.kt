package com.thelightphone.sdk.shared

import kotlin.time.Instant

data class LightServerPushCredentials(
    val pushEndpoint: String,
    val pushRegistrationDate: Instant,
    /** VAPID public key and auth secret from UnifiedPush, kept across restarts. */
    val pubKey: String? = null,
    val auth: String? = null,
)
data class LightServerData(val pushCredentials: LightServerPushCredentials?)