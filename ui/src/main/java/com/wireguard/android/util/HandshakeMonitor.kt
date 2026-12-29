/*
 * Copyright © 2026 SCIONtra / WireGuard Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.wireguard.android.util

import androidx.annotation.ColorRes
import androidx.annotation.StringRes
import com.wireguard.android.R

/** What the handshakes say about a running IP tunnel, from worst to best. */
enum class ConnectionState(@get:StringRes val title: Int, @get:ColorRes val color: Int) {
    /** There is no peer to connect to. */
    NO_PEER(R.string.status_no_peer, R.color.status_initial),

    /** Nothing was sent yet. WireGuard contacts the server only once there is something to send. */
    WAITING(R.string.status_waiting, R.color.scitra_outline),
    NO_RESPONSE(R.string.status_no_response, R.color.scitra_error),
    CONNECTING(R.string.status_connecting, R.color.status_initial),
    CONNECTED(R.string.status_connected, R.color.status_green),
}

/**
 * Tells from the statistics of the peers whether they answer. An old handshake alone is no problem,
 * because an idle tunnel does not renew it; data that was sent without any answer is.
 */
class HandshakeMonitor {
    private class Peer(val rx: Long, val tx: Long, val handshake: Long, val unansweredSince: Long?)

    private val peers = HashMap<Any, Peer>()

    fun reset() = peers.clear()

    /** [now] is a monotonic time and [wallClock] the time of day that [handshake] refers to; all in milliseconds. */
    fun update(key: Any, rx: Long, tx: Long, handshake: Long, now: Long, wallClock: Long): ConnectionState {
        // Counters that went down belong to a tunnel that was restarted.
        val last = peers[key]?.takeIf { tx >= it.tx && rx >= it.rx }
        val unansweredSince = when {
            // Of the time before the first look, only a missing handshake tells that nothing came back.
            last == null -> now.takeIf { handshake == 0L && tx > 0 }
            rx != last.rx || handshake != last.handshake -> null
            tx != last.tx -> last.unansweredSince ?: now
            else -> last.unansweredSince
        }
        peers[key] = Peer(rx, tx, handshake, unansweredSince)

        val noAnswer = unansweredSince != null && now - unansweredSince >= ANSWER_TIMEOUT_MILLIS
        return when {
            handshake != 0L && !(noAnswer && wallClock - handshake > SESSION_MILLIS) -> ConnectionState.CONNECTED
            noAnswer -> ConnectionState.NO_RESPONSE
            unansweredSince != null -> ConnectionState.CONNECTING
            else -> ConnectionState.WAITING
        }
    }

    companion object {
        /** Three handshake attempts of WireGuard. */
        const val ANSWER_TIMEOUT_MILLIS = 15_000L

        /** WireGuard does not use the keys of a handshake for longer than this. */
        const val SESSION_MILLIS = 180_000L
    }
}
