package com.example.playback.dsd

import android.app.Application
import android.content.Intent
import android.net.Uri
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class DsdOpenRequestTest {
    @Test fun acceptsGrantedContentDocumentsWithDsdOrGenericTypes() {
        val content = Uri.parse("content://files.example/document/song")
        val valid = Intent(Intent.ACTION_VIEW).setDataAndType(content, "audio/x-dsf")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        assertEquals(content, DsdOpenRequest.uri(valid))
        assertEquals(content, DsdOpenRequest.uri(Intent(valid).setDataAndType(content, "application/octet-stream")))
        assertNull(DsdOpenRequest.uri(Intent(valid).setFlags(0)))
        assertNull(DsdOpenRequest.uri(Intent(valid).setDataAndType(content, "audio/flac")))
        assertNull(DsdOpenRequest.uri(Intent(valid).setDataAndType(Uri.parse("file:///data/private"), "audio/x-dsf")))
        assertNull(DsdOpenRequest.uri(Intent(valid).setDataAndType(Uri.parse("https://files.example/test"), "audio/x-dsf")))
    }

    @Test fun recognizesDsdByContainerRatherThanTheClaimedMimeType() {
        val dsf = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).put("DSD ".toByteArray()).putLong(28).array()
        assertEquals("DSF", DsdOpenRequest.format(dsf))
        assertEquals("DFF", DsdOpenRequest.format("FRM812345678DSD ".toByteArray()))
        assertNull(DsdOpenRequest.format("RIFF12345678WAVE".toByteArray()))
    }
}
