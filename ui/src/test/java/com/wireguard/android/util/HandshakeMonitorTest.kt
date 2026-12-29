/*
 * Copyright © 2026 SCIONtra / WireGuard Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.wireguard.android.util

import com.wireguard.android.util.ConnectionState.CONNECTED
import com.wireguard.android.util.ConnectionState.CONNECTING
import com.wireguard.android.util.ConnectionState.NO_RESPONSE
import com.wireguard.android.util.ConnectionState.WAITING
import org.junit.Assert.assertEquals
import org.junit.Test

class HandshakeMonitorTest {
    private val monitor = HandshakeMonitor()

    /** [second] counts from the start of the test, as does [handshake]; null means there was none. */
    private fun at(second: Int, rx: Long, tx: Long, handshake: Int? = null, key: String = "peer") =
        monitor.update(key, rx, tx, handshake?.let { WALL + it * 1000L } ?: 0L, second * 1000L, WALL + second * 1000L)

    @Test
    fun `tunnel that sent nothing is not reported as broken`() {
        assertEquals(WAITING, at(0, 0, 0))
        assertEquals(WAITING, at(600, 0, 0))
    }

    @Test
    fun `missing answer is reported after the timeout`() {
        assertEquals(WAITING, at(0, 0, 0))
        assertEquals(CONNECTING, at(1, 0, 148))
        assertEquals(CONNECTING, at(15, 0, 444))
        assertEquals(NO_RESPONSE, at(16, 0, 592))
    }

    @Test
    fun `late handshake connects`() {
        at(0, 0, 148)
        assertEquals(NO_RESPONSE, at(20, 0, 592))
        assertEquals(CONNECTED, at(21, 92, 740, handshake = 21))
    }

    @Test
    fun `idle tunnel with an old handshake stays connected`() {
        assertEquals(CONNECTED, at(1000, 5000, 5000, handshake = 0))
        assertEquals(CONNECTED, at(1100, 5000, 5000, handshake = 0))
    }

    @Test
    fun `server that disappears is reported once the session has ended`() {
        assertEquals(CONNECTED, at(0, 5000, 5000, handshake = 0))
        assertEquals(CONNECTED, at(60, 5000, 6000, handshake = 0))
        assertEquals(CONNECTED, at(170, 5000, 7000, handshake = 0))
        assertEquals(NO_RESPONSE, at(181, 5000, 8000, handshake = 0))
    }

    @Test
    fun `idle tunnel gets time to answer when it is used again`() {
        assertEquals(CONNECTED, at(1000, 5000, 5000, handshake = 0))
        assertEquals(CONNECTED, at(1001, 5000, 5148, handshake = 0))
        assertEquals(CONNECTED, at(1002, 5092, 5148, handshake = 1002))
        assertEquals(CONNECTED, at(1100, 5092, 5148, handshake = 1002))
    }

    @Test
    fun `restarted tunnel starts over`() {
        at(0, 0, 148)
        assertEquals(NO_RESPONSE, at(20, 0, 592))
        assertEquals(CONNECTING, at(21, 0, 148))
        assertEquals(CONNECTING, at(30, 0, 296))
    }

    @Test
    fun `peers are judged separately and the best one counts`() {
        at(0, 0, 148, key = "a")
        assertEquals(NO_RESPONSE, at(20, 0, 592, key = "a"))
        assertEquals(CONNECTED, at(20, 92, 148, handshake = 20, key = "b"))
        assertEquals(CONNECTED, maxOf(NO_RESPONSE, CONNECTED))
        assertEquals(NO_RESPONSE, maxOf(WAITING, NO_RESPONSE))
    }

    private companion object {
        const val WALL = 1_700_000_000_000L
    }
}
