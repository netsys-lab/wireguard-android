package com.wireguard.android.util

import com.wireguard.android.model.FlowDto

data class FlowRates(
    val txBitsPerSec: Double,
    val rxBitsPerSec: Double,
    val txPktsPerSec: Double,
    val rxPktsPerSec: Double,
) {
    val combinedBitsPerSec: Double get() = txBitsPerSec + rxBitsPerSec
    val combinedPktsPerSec: Double get() = txPktsPerSec + rxPktsPerSec
}

data class FlowRateSample(
    val txBytes: Long,
    val rxBytes: Long,
    val txPackets: Long,
    val rxPackets: Long,
    val timeMillis: Long,
)

class FlowRateCalculator {
    private val baselines = mutableMapOf<Long, FlowRateSample>()

    fun push(current: FlowDto, now: Long = System.nanoTime() / 1_000_000): FlowRates {
        val sample = FlowRateSample(
            txBytes = current.txBytes,
            rxBytes = current.rxBytes,
            txPackets = current.txPackets,
            rxPackets = current.rxPackets,
            timeMillis = now,
        )

        val prev = baselines.put(current.id, sample)

        if (prev == null) return FlowRates(0.0, 0.0, 0.0, 0.0)

        val dtMs = now - prev.timeMillis
        if (dtMs <= 0) return FlowRates(0.0, 0.0, 0.0, 0.0)

        val dtSec = dtMs / 1000.0

        val txBytesDelta = sample.txBytes - prev.txBytes
        val rxBytesDelta = sample.rxBytes - prev.rxBytes

        if (txBytesDelta < 0 || rxBytesDelta < 0) {
            return FlowRates(0.0, 0.0, 0.0, 0.0)
        }

        val txPktsDelta = sample.txPackets - prev.txPackets
        val rxPktsDelta = sample.rxPackets - prev.rxPackets

        if (txPktsDelta < 0 || rxPktsDelta < 0) {
            return FlowRates(0.0, 0.0, 0.0, 0.0)
        }

        return FlowRates(
            txBitsPerSec = FlowRateFormatter.bitsPerSecond(txBytesDelta, dtMs),
            rxBitsPerSec = FlowRateFormatter.bitsPerSecond(rxBytesDelta, dtMs),
            txPktsPerSec = txPktsDelta / dtSec,
            rxPktsPerSec = rxPktsDelta / dtSec,
        )
    }

    fun reset() {
        baselines.clear()
    }

    fun retainFlows(ids: Set<Long>) {
        baselines.keys.retainAll(ids)
    }
}
