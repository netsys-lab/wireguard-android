package com.wireguard.android.util

import com.wireguard.android.util.ScitraNotify.Duration
import com.wireguard.android.util.ScitraNotify.Type
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationMessageTest {

    @Test
    fun `short text stays for the requested duration`() {
        assertEquals(Duration.LONG.millis, notificationMillis(Duration.LONG, 20))
        assertEquals(Duration.SHORT.millis, notificationMillis(Duration.SHORT, 5))
    }

    @Test
    fun `long text stays longer`() {
        assertTrue(notificationMillis(Duration.LONG, 100) > Duration.LONG.millis)
    }

    @Test
    fun `reading time is capped`() {
        assertEquals(10_000L, notificationMillis(Duration.LONG, 5_000))
    }

    @Test
    fun `indefinite stays indefinite`() {
        assertEquals(Duration.INDEFINITE.millis, notificationMillis(Duration.INDEFINITE, 500))
    }

    @Test
    fun `import result type follows what was imported`() {
        assertEquals(Type.SUCCESS, TunnelImporter.resultType(imported = 1, failed = 0))
        assertEquals(Type.WARNING, TunnelImporter.resultType(imported = 2, failed = 1))
        assertEquals(Type.ERROR, TunnelImporter.resultType(imported = 0, failed = 1))
        assertEquals(Type.ERROR, TunnelImporter.resultType(imported = 0, failed = 3))
    }
}
