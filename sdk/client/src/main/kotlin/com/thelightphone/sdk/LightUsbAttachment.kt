package com.thelightphone.sdk

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * One-shot hand-off from [LightUsbAttachActivity] to the tool UI: an Android
 * Auto accessory just attached and the tool was brought forward, so a screen
 * can open it immediately (a head unit resets the link if nothing answers its
 * version request).
 */
object LightUsbAttachment {
    @Volatile
    private var pending = false
    private val _attachments = MutableStateFlow(0L)

    /** Increases whenever a USB accessory attaches; screens observe this. */
    val attachments: StateFlow<Long> = _attachments.asStateFlow()

    @Synchronized
    fun notifyAttached() {
        pending = true
        _attachments.value = _attachments.value + 1
    }

    /** True once per attachment. */
    @Synchronized
    fun consume(): Boolean {
        val wasPending = pending
        pending = false
        return wasPending
    }
}
