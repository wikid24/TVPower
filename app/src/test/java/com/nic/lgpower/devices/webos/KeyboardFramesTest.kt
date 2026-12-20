package com.nic.lgpower.devices.webos

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboardFramesTest {
    private val denied = JSONObject("""{"type":"error","id":"c3","error":"401 insufficient permissions","payload":{}}""")

    @Test fun errorTextComesFromTopLevelWhenPayloadIsEmpty() =
        assertEquals("401 insufficient permissions", frameErrorText(denied))

    @Test fun payloadErrorTextWins() =
        assertEquals("Must subscribe", frameErrorText(JSONObject(
            """{"type":"response","payload":{"returnValue":false,"errorText":"Must subscribe"},"error":"500"}""")))

    @Test fun noTextAnywhereIsNull() =
        assertNull(frameErrorText(JSONObject("""{"type":"error","payload":{}}""")))

    @Test fun permissionErrorsAreRecognised() {
        assertTrue(isPermissionError("401 insufficient permissions"))
        assertTrue(isPermissionError("401 insufficient permissions (not registered)"))
        assertTrue(isPermissionError("Insufficient permissions"))
        assertFalse(isPermissionError("500 Application error"))
        assertFalse(isPermissionError("Timeout. Is the TV on and reachable?"))
    }

    @Test fun focusFollowsCurrentWidget() {
        fun focus(json: String) = keyboardFocusOf(JSONObject(json))
        assertEquals(KeyboardFocus.FIELD, focus(
            """{"type":"response","payload":{"returnValue":true,"currentWidget":{"focus":true,"contentType":"text"}}}"""))
        assertEquals(KeyboardFocus.NO_FIELD, focus(
            """{"type":"response","payload":{"returnValue":true,"currentWidget":{"focus":false}}}"""))
        assertEquals(KeyboardFocus.UNKNOWN, focus(
            """{"type":"response","payload":{"returnValue":true,"subscribed":true}}"""))
        assertEquals(KeyboardFocus.UNKNOWN, focus(
            """{"type":"response","payload":{"returnValue":true,"currentWidget":{"contentType":"text"}}}"""))
        assertEquals(KeyboardFocus.UNKNOWN, focus("""{"type":"error","error":"401 insufficient permissions","payload":{}}"""))
        assertEquals(KeyboardFocus.UNKNOWN, focus("""{"type":"response","payload":{"returnValue":false}}"""))
    }

    @Test fun strayErrorOnAGoodResponseIsNotAFailure() {
        fun failed(json: String) = responseFailed(JSONObject(json))
        assertFalse(failed("""{"type":"response","error":"500 stray","payload":{"returnValue":true}}"""))
        assertTrue(failed("""{"type":"response","error":"500 bad","payload":{}}"""))
        assertTrue(failed("""{"type":"response","payload":{"returnValue":false}}"""))
        assertFalse(failed("""{"type":"response","payload":{"volume":5}}"""))
    }
}
