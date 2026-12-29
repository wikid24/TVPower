package com.nic.lgpower.core.network

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class AppHttpTest {

    @Test
    fun readBoundedBytes_enforcesMaxBytesLimit() {
        val small = "hello world".toResponseBody("text/plain".toMediaType())
        assertEquals("hello world", AppHttp.readBoundedUtf8(small, maxBytes = 32))

        val exact = ByteArray(16) { it.toByte() }.toResponseBody("application/octet-stream".toMediaType())
        assertArrayEquals(ByteArray(16) { it.toByte() }, AppHttp.readBoundedBytes(exact, maxBytes = 16))

        val oversized = ByteArray(64) { 1 }.toResponseBody("application/octet-stream".toMediaType())
        assertNull(AppHttp.readBoundedBytes(oversized, maxBytes = 32))
        assertNull(AppHttp.readBoundedBytes(null, maxBytes = 32))
    }

    @Test
    fun newLanBuilder_blocksNonLanHostsAndDisablesRedirects() {
        val client = AppHttp.newLanBuilder(trustAll = false).build()
        assertTrue(!client.followRedirects)
        assertTrue(!client.followSslRedirects)

        val req = Request.Builder().url("http://example.com/api").build()
        val ex = runCatching { client.newCall(req).execute() }.exceptionOrNull()
        assertTrue("Expected IOException blocking non-LAN host, got: $ex", ex is IOException)
    }

    @Test
    fun baseClient_blocksCleartextHttpToPublicHosts() {
        val req = Request.Builder().url("http://example.com/").build()
        val ex = runCatching { AppHttp.base.newCall(req).execute() }.exceptionOrNull()
        assertTrue("Expected IOException blocking public cleartext HTTP, got: $ex", ex is IOException)
    }
}
