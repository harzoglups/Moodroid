package com.moode.android.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MoodeCommandsTest {
    @Test
    fun buildCommandUrl_encodesCommand() {
        assertEquals(
            "http://192.168.1.10/command/?cmd=set_volume%20-up%205",
            buildCommandUrl("http://192.168.1.10", "set_volume -up 5")
        )
    }

    @Test
    fun buildCommandUrl_acceptsTrailingSlash() {
        assertEquals(
            "http://moode.local/command/?cmd=get_volume",
            buildCommandUrl("http://moode.local/", "get_volume")
        )
    }

    @Test
    fun buildCommandUrl_rejectsInvalidUrl() {
        assertNull(buildCommandUrl("moode.local", "get_volume"))
    }

    @Test
    fun parseVolume_readsStringAndNumber() {
        assertEquals(44, parseVolume("{\"volume\":\"44\",\"muted\":\"no\"}"))
        assertEquals(0, parseVolume("{\"volume\": 0}"))
    }

    @Test
    fun parseVolume_rejectsUnexpectedResponses() {
        assertNull(parseVolume(""))
        assertNull(parseVolume("<html>Unknown command</html>"))
        assertNull(parseVolume("{\"volume\":\"250\"}"))
    }
}
