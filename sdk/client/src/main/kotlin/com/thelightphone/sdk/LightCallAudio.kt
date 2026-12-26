package com.thelightphone.sdk

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.util.Log

/**
 * Keeps phone calls audible while Light Car is projecting.
 *
 * Android's playback capture does not include cellular call audio, so calls
 * cannot be sent over the Android Auto media channel. While a call is active,
 * if no Bluetooth or wired communication device is connected, this routes the
 * call to the phone's loudspeaker so it can be heard in the car. An external
 * headset or paired car kit is left alone. The previous routing is restored
 * when the call ends or projection stops.
 */
object LightCallAudio {
    private const val TAG = "LightCallAudio"
    private const val POLL_MS = 300L

    /**
     * Optional sink for routing failures the host wants in a visible
     * connection log. Messages are written for the user, not raw stacks.
     */
    @Volatile
    var diagnostics: ((String) -> Unit)? = null

    private fun report(message: String) {
        Log.w(TAG, message)
        runCatching { diagnostics?.invoke(message) }
    }

    private val lock = Any()
    @Volatile
    private var running = false
    private var thread: Thread? = null

    // Only touched by the watcher thread.
    private var previousSpeakerOn = false
    private var previousDevice: AudioDeviceInfo? = null
    private var changedSpeaker = false
    private var changedDevice = false
    private var speakerRouteFailed = false

    fun start(context: Context) {
        synchronized(lock) {
            if (running) return
            running = true
            val appContext = context.applicationContext
            try {
                thread = Thread({ watch(appContext) }, "light-call-audio").apply {
                    isDaemon = true
                    start()
                }
            } catch (e: Throwable) {
                running = false
                thread = null
                throw e
            }
        }
    }

    fun stop() {
        val current: Thread?
        synchronized(lock) {
            if (!running && thread == null) return
            running = false
            current = thread
            thread = null
        }
        current?.interrupt()
        if (current != null && current !== Thread.currentThread()) {
            runCatching { current.join(600) }
        }
    }

    private fun watch(context: Context) {
        val audio = runCatching { context.getSystemService(AudioManager::class.java) }.getOrNull()
        if (audio == null) report("Call audio routing unavailable: audio service not found")
        try {
            while (running) {
                if (audio != null) {
                    val mode = runCatching { audio.mode }.getOrDefault(AudioManager.MODE_NORMAL)
                    when (mode) {
                        AudioManager.MODE_IN_CALL, AudioManager.MODE_IN_COMMUNICATION -> ensureAudible(audio)
                        else -> restore(audio)
                    }
                }
                try {
                    Thread.sleep(POLL_MS)
                } catch (_: InterruptedException) {
                    break
                }
            }
        } finally {
            restore(audio)
        }
    }

    private fun ensureAudible(audio: AudioManager) {
        val current = runCatching { audio.communicationDevice }.getOrNull()
        if (current != null && isExternal(current)) {
            // A Bluetooth or wired device (including a paired car kit) is
            // already handling the call; leave it selected.
            forgetOverride()
            speakerRouteFailed = false
            return
        }
        if (current?.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) {
            speakerRouteFailed = false
            return
        }

        if (!changedSpeaker && !changedDevice) {
            previousDevice = current
            previousSpeakerOn = runCatching { audio.isSpeakerphoneOn }.getOrDefault(false)
        }

        val speaker = runCatching {
            audio.availableCommunicationDevices.firstOrNull {
                it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
            }
        }.getOrNull()
        if (speaker != null && runCatching { audio.setCommunicationDevice(speaker) }.getOrDefault(false)) {
            if (!changedDevice) Log.i(TAG, "Call audio routed to phone speaker")
            changedDevice = true
            changedSpeaker = false
            speakerRouteFailed = false
            return
        }

        @Suppress("DEPRECATION")
        if (runCatching { audio.isSpeakerphoneOn = true }.isSuccess) {
            if (!changedSpeaker) Log.i(TAG, "Call audio routed to speakerphone")
            changedSpeaker = true
            speakerRouteFailed = false
        } else if (!speakerRouteFailed) {
            speakerRouteFailed = true
            report("Call audio could not be routed to the phone speaker")
        }
    }

    private fun restore(audio: AudioManager?) {
        if (audio == null) return
        if (changedDevice) {
            val current = runCatching { audio.communicationDevice }.getOrNull()
            if (current == null || !isExternal(current)) {
                val previous = previousDevice
                runCatching {
                    if (previous != null && previous.type != AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) {
                        audio.setCommunicationDevice(previous)
                    } else {
                        audio.clearCommunicationDevice()
                    }
                }.onFailure {
                    report("Could not restore call audio routing: ${it.message ?: it::class.simpleName}")
                }
            }
            changedDevice = false
        }
        if (changedSpeaker) {
            @Suppress("DEPRECATION")
            runCatching { audio.isSpeakerphoneOn = previousSpeakerOn }.onFailure {
                report("Could not restore the speakerphone setting: ${it.message ?: it::class.simpleName}")
            }
            changedSpeaker = false
        }
        speakerRouteFailed = false
        previousDevice = null
    }

    private fun forgetOverride() {
        changedDevice = false
        changedSpeaker = false
        previousDevice = null
    }

    private fun isExternal(device: AudioDeviceInfo): Boolean = when (device.type) {
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_BLE_HEADSET,
        AudioDeviceInfo.TYPE_BLE_SPEAKER,
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_HEARING_AID,
        AudioDeviceInfo.TYPE_LINE_ANALOG,
        AudioDeviceInfo.TYPE_LINE_DIGITAL,
        AudioDeviceInfo.TYPE_AUX_LINE,
        -> true
        else -> false
    }
}
