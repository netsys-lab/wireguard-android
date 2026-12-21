package com.wireguard.android.util

import org.junit.Assert.assertEquals
import org.junit.Test

class FlowRateFormatterTest {

    @Test
    fun `zero bits per second`() {
        assertEquals("0 bit/s", FlowRateFormatter.formatBitsPerSec(0.0))
    }

    @Test
    fun `negative bits per second`() {
        assertEquals("0 bit/s", FlowRateFormatter.formatBitsPerSec(-1.0))
    }

    @Test
    fun `bits per second under 1000`() {
        assertEquals("500 bit/s", FlowRateFormatter.formatBitsPerSec(500.0))
    }

    @Test
    fun `kilobits per second`() {
        assertEquals("5.0 Kbit/s", FlowRateFormatter.formatBitsPerSec(5000.0))
    }

    @Test
    fun `megabits per second`() {
        assertEquals("10.5 Mbit/s", FlowRateFormatter.formatBitsPerSec(10_500_000.0))
    }

    @Test
    fun `gigabits per second`() {
        assertEquals("1.50 Gbit/s", FlowRateFormatter.formatBitsPerSec(1_500_000_000.0))
    }

    @Test
    fun `zero packets per second`() {
        assertEquals("0 pkt/s", FlowRateFormatter.formatPktsPerSec(0.0))
    }

    @Test
    fun `packets per second under 1000`() {
        assertEquals("500 pkt/s", FlowRateFormatter.formatPktsPerSec(500.0))
    }

    @Test
    fun `kilopackets per second`() {
        assertEquals("1.5 Kpkt/s", FlowRateFormatter.formatPktsPerSec(1500.0))
    }

    @Test
    fun `combined rate format`() {
        val rates = FlowRates(txBitsPerSec = 1_000_000.0, rxBitsPerSec = 2_000_000.0, txPktsPerSec = 100.0, rxPktsPerSec = 200.0)
        val result = FlowRateFormatter.formatCombinedRate(rates)
        assertEquals("3.0 Mbit/s · 300 pkt/s", result)
    }

    @Test
    fun `bytes delta converts to bits per second`() {
        // 78_200 bytes in 1 s (mock peer RX slope) = 625.6 Kbit/s
        assertEquals(625_600.0, FlowRateFormatter.bitsPerSecond(78_200, 1_000), 0.001)
        assertEquals("625.6 Kbit/s", FlowRateFormatter.formatBitsPerSec(FlowRateFormatter.bitsPerSecond(78_200, 1_000)))
    }

    @Test
    fun `bits per second scales with interval`() {
        assertEquals(4_000.0, FlowRateFormatter.bitsPerSecond(1_000, 2_000), 0.001)
    }

    @Test
    fun `counter reset or empty interval yields zero`() {
        assertEquals(0.0, FlowRateFormatter.bitsPerSecond(-5, 1_000), 0.0)
        assertEquals(0.0, FlowRateFormatter.bitsPerSecond(100, 0), 0.0)
    }

    @Test
    fun `header and app list format identically`() {
        val bps = FlowRateFormatter.bitsPerSecond(110_325, 1_000)
        assertEquals("882.6 Kbit/s", FlowRateFormatter.formatBitsPerSec(bps))
    }

    @Test
    fun `totals in megabytes`() {
        assertEquals("0.0 MB", FlowRateFormatter.formatTotalBytes(0))
        assertEquals("0.0 MB", FlowRateFormatter.formatTotalBytes(-1))
        assertEquals("1.2 MB", FlowRateFormatter.formatTotalBytes(1_240_000))
        assertEquals("999.9 MB", FlowRateFormatter.formatTotalBytes(999_900_000))
        assertEquals("1.50 GB", FlowRateFormatter.formatTotalBytes(1_500_000_000))
    }

    @Test
    fun `rate parts match combined format`() {
        assertEquals("613.3" to "Kbit/s", FlowRateFormatter.formatBitsPerSecParts(613_300.0))
        assertEquals("0" to "bit/s", FlowRateFormatter.formatBitsPerSecParts(0.0))
        for (bps in listOf(0.0, 500.0, 5_000.0, 10_500_000.0, 1_500_000_000.0)) {
            val (v, u) = FlowRateFormatter.formatBitsPerSecParts(bps)
            assertEquals(FlowRateFormatter.formatBitsPerSec(bps), "$v $u")
        }
    }
}
