package com.wireguard.android.util

import com.wireguard.android.model.FlowDto
import com.wireguard.android.model.FlowEgressKind
import com.wireguard.android.model.flowProtocolName
import org.json.JSONArray
import org.json.JSONObject

data class FlowRowData(
    val flow: FlowDto,
    val rates: FlowRates,
    val displayDestination: String?,
    val displaySecondary: String?,
    val statusLabel: String,
    val statusDotColorRes: Int,
    val scionBadgeVisible: Boolean,
    val protocolLabel: String,
    val txRateText: String,
    val rxRateText: String,
    val combinedRateText: String,
)

object FlowSortFilter {

    fun filterSCIONOnly(flows: List<FlowDto>): List<FlowDto> {
        val scionFlows = flows.filter { it.egressKindEnum == FlowEgressKind.SCION }
        val ipCount = flows.count { it.egressKindEnum == FlowEgressKind.IP }
        val unknownCount = flows.count { it.egressKindEnum == FlowEgressKind.UNKNOWN }
        FlowLog.d("[FLOW-DEBUG] [FlowSortFilter] filterSCIONOnly: total=${flows.size} -> SCION=${scionFlows.size}, IP=$ipCount, UNKNOWN=$unknownCount")
        if (flows.isNotEmpty() && scionFlows.isEmpty()) {
            FlowLog.w("[FLOW-DEBUG] [FlowSortFilter] filterSCIONOnly: ALL ${flows.size} flows filtered out! EgressKinds: ${flows.map { "id=${it.id}:kind=${it.egressKind}:enum=${it.egressKindEnum}" }}")
        }
        return scionFlows
    }

    suspend fun computeRowData(
        flows: List<FlowDto>,
        calculator: FlowRateCalculator,
        statusColorMap: Map<String, Int>,
    ): List<FlowRowData> {
        calculator.retainFlows(flows.mapTo(mutableSetOf()) { it.id })
        if (flows.isEmpty()) return emptyList()

        val ratesMap = mutableMapOf<Long, FlowRates>()
        val now = System.nanoTime() / 1_000_000
        for (f in flows) {
            ratesMap[f.id] = calculator.push(f, now)
        }

        return flows.map { f ->
            val rates = ratesMap[f.id] ?: FlowRates(0.0, 0.0, 0.0, 0.0)
            val statusUpper = f.status.uppercase(java.util.Locale.ROOT)
            val dotColor = statusColorMap[statusUpper] ?: statusColorMap["UNKNOWN"] ?: android.R.color.darker_gray
            val scionBadge = f.egressKindEnum == FlowEgressKind.SCION
            val protoLabel = flowProtocolName(f.protocol)

            FlowRowData(
                flow = f,
                rates = rates,
                displayDestination = f.displayDestination,
                displaySecondary = f.displaySecondaryDestination,
                statusLabel = statusUpper,
                statusDotColorRes = dotColor,
                scionBadgeVisible = scionBadge,
                protocolLabel = protoLabel,
                txRateText = FlowRateFormatter.formatBitsPerSec(rates.txBitsPerSec),
                rxRateText = FlowRateFormatter.formatBitsPerSec(rates.rxBitsPerSec),
                combinedRateText = FlowRateFormatter.formatCombinedRate(rates),
            )
        }
    }

    fun sortFlows(flows: List<FlowDto>, ratesMap: Map<Long, FlowRates>): List<FlowDto> {
        return flows.sortedWith(compareByDescending<FlowDto> { f ->
            ratesMap[f.id]?.combinedBitsPerSec ?: 0.0
        }.thenByDescending { f ->
            ratesMap[f.id]?.combinedPktsPerSec ?: 0.0
        }.thenByDescending { f ->
            parseLastSeenEpoch(f.lastSeen)
        }.thenBy { f ->
            f.id
        })
    }

    private fun parseLastSeenEpoch(lastSeen: String?): Long {
        if (lastSeen == null) return 0L
        return try {
            java.time.Instant.parse(lastSeen).toEpochMilli()
        } catch (_: Exception) {
            0L
        }
    }
}
