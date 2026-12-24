package com.thelightphone.sdk

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LightUsbAttachmentTest {

    @Test
    fun `an attachment is handed off once`() {
        // Drain anything another test left behind.
        LightUsbAttachment.consume()
        assertFalse(LightUsbAttachment.consume())
        val before = LightUsbAttachment.attachments.value
        LightUsbAttachment.notifyAttached()
        assertEquals(before + 1, LightUsbAttachment.attachments.value)
        assertTrue(LightUsbAttachment.consume())
        assertFalse(LightUsbAttachment.consume())
    }
}
