package com.wireguard.android.util

import java.util.Locale

/**
 * Single source of truth for throughput and volume formatting on the tunnel screens.
 *
 * Rates are always shown in bits per second with decimal (SI) prefixes
 * (bit/s, Kbit/s, Mbit/s, Gbit/s). Transferred totals are shown in decimal megabytes.
 * Both the header speed and the per-app/per-flow rates must go through [bitsPerSecond]
 * and [formatBitsPerSec] so they are computed and displayed identically.
 */
object FlowRateFormatter {
    /**
     * Converts a byte-counter delta measured over [elapsedMillis] into bits per second.
     * Negative deltas (counter reset) and non-positive intervals yield 0.
     */
    fun bitsPerSecond(deltaBytes: Long, elapsedMillis: Long): Double {
        if (deltaBytes < 0 || elapsedMillis <= 0) return 0.0
        return deltaBytes * 8.0 * 1000.0 / elapsedMillis
    }

    fun formatBitsPerSec(bps: Double): String {
        val (value, unit) = formatBitsPerSecParts(bps)
        return "$value $unit"
    }

    /** Same scaling as [formatBitsPerSec], split into number and unit (e.g. "613.3" to "Kbit/s"). */
    fun formatBitsPerSecParts(bps: Double): Pair<String, String> = when {
        bps <= 0 -> "0" to "bit/s"
        bps < 1_000 -> "%.0f".format(Locale.US, bps) to "bit/s"
        bps < 1_000_000 -> "%.1f".format(Locale.US, bps / 1_000) to "Kbit/s"
        bps < 1_000_000_000 -> "%.1f".format(Locale.US, bps / 1_000_000) to "Mbit/s"
        else -> "%.2f".format(Locale.US, bps / 1_000_000_000) to "Gbit/s"
    }

    /** Transferred volume in decimal megabytes (switches to GB from 1000 MB). */
    fun formatTotalBytes(bytes: Long): String {
        val mb = bytes.coerceAtLeast(0) / 1_000_000.0
        return if (mb < 1_000) "%.1f MB".format(Locale.US, mb)
        else "%.2f GB".format(Locale.US, mb / 1_000)
    }

    fun formatPktsPerSec(pps: Double): String = when {
        pps <= 0 -> "0 pkt/s"
        pps < 1_000 -> "%.0f pkt/s".format(Locale.US, pps)
        else -> "%.1f Kpkt/s".format(Locale.US, pps / 1_000)
    }

    fun formatCombinedRate(rate: FlowRates): String {
        val bits = formatBitsPerSec(rate.combinedBitsPerSec)
        val pkts = formatPktsPerSec(rate.combinedPktsPerSec)
        return "$bits · $pkts"
    }

    fun formatDirectionRate(bitsPerSec: Double, pktsPerSec: Double): String {
        val bits = formatBitsPerSec(bitsPerSec)
        val pkts = formatPktsPerSec(pktsPerSec)
        return "$bits\n$pkts"
    }
}
