package com.wireguard.android.util

import com.wireguard.android.model.FlowContextState
import com.wireguard.android.model.FlowPathDomain
import com.wireguard.android.model.FlowPathState
import com.wireguard.android.model.FlowDto
import com.wireguard.android.model.flowProtocolName
import com.wireguard.android.model.formatFlowEndpoint
import com.wireguard.android.model.HopDetailUiModel
import com.wireguard.android.model.OverrideState
import com.wireguard.android.model.PathBadge
import com.wireguard.android.model.PathDetailsUiModel
import com.wireguard.android.model.PathPreviewUiModel
import com.wireguard.android.model.PathSectionState
import com.wireguard.android.model.PolicyState
import java.time.Duration
import java.time.Instant

object FlowPathUiMapper {

    fun toFlowContext(flow: FlowDto): FlowContextState.Ready {
        return FlowContextState.Ready(
            flowId = flow.id,
            protocol = flowProtocolName(flow.protocol),
            ipVersion = flow.ipVersion,
            endpointA = formatFlowEndpoint(flow.endpointA.address, flow.endpointA.port, flow.protocol),
            endpointB = formatFlowEndpoint(flow.endpointB.address, flow.endpointB.port, flow.protocol),
            localEndpoint = formatFlowEndpoint(flow.localIP, flow.localPort, flow.protocol),
            remoteEndpoint = formatFlowEndpoint(flow.remoteIP, flow.remotePort, flow.protocol),
            destinationIA = flow.dstIA,
            scionDstHost = flow.scionDstIP,
            scionDstPort = null,
            txBytes = flow.txBytes,
            rxBytes = flow.rxBytes,
            txPackets = flow.txPackets,
            rxPackets = flow.rxPackets,
            txRateBitsPerSec = 0,
            rxRateBitsPerSec = 0,
            txRatePacketsPerSec = 0,
            rxRatePacketsPerSec = 0,
            lastActivity = parseInstant(flow.lastSeen),
            flowStatus = flow.status,
            canOverridePath = flow.canOverridePath,
        )
    }

    fun toPathSection(
        flowPathState: FlowPathState,
        effectiveDomain: FlowPathDomain?,
    ): PathSectionState {
        when (flowPathState.queryState) {
            com.wireguard.android.model.PathQueryState.PENDING -> return PathSectionState.Pending
            com.wireguard.android.model.PathQueryState.EMPTY -> return PathSectionState.Empty
            com.wireguard.android.model.PathQueryState.ERROR -> return PathSectionState.Error(
                "Path lookup failed"
            )
            com.wireguard.android.model.PathQueryState.READY -> {}
            com.wireguard.android.model.PathQueryState.UNKNOWN -> return PathSectionState.Loading
        }

        val effectiveFp = flowPathState.effectiveFingerprint
            ?: (flowPathState.overrideFingerprint?.takeIf { flowPathState.overrideState == com.wireguard.android.model.OverrideState.ACTIVE })
            ?: flowPathState.paths.firstOrNull()?.fingerprint

        val paths = flowPathState.paths.map { toPreview(it, emptyList()) }
        val previewsWithBadges = paths.map { p ->
            val domain = flowPathState.paths.find { it.fingerprint == p.fingerprint }!!
            val badges = CandidateSelector.deriveBadges(domain, flowPathState.paths)
            val isCurrentPath = p.fingerprint == effectiveFp
            p.copy(
                badges = badges + overrideBadge(p.fingerprint, flowPathState),
                isCurrent = isCurrentPath,
            )
        }

        val effectivePath = (effectiveFp?.let { fp -> previewsWithBadges.find { it.fingerprint == fp } }
            ?: previewsWithBadges.firstOrNull { it.isCurrent }
            ?: previewsWithBadges.firstOrNull())
            ?.copy(isCurrent = true)

        val quickCandidates = CandidateSelector.quickCandidates(previewsWithBadges)

        return PathSectionState.Ready(
            paths = previewsWithBadges,
            effectiveFingerprint = effectiveFp ?: flowPathState.effectiveFingerprint,
            overrideState = flowPathState.overrideState,
            overrideFingerprint = flowPathState.overrideFingerprint,
            policyState = flowPathState.policyState,
            policyName = flowPathState.policyName,
            effectivePath = effectivePath,
            quickCandidates = quickCandidates,
        )
    }

    fun toPreview(domain: FlowPathDomain, badges: List<PathBadge>): PathPreviewUiModel {
        val uniqueAsGroups = groupInterfacesByAs(domain.interfaces)
        val compactRoute = deriveCompactRoute(uniqueAsGroups, domain.display)
        val uniqueLinks = if (uniqueAsGroups.size > 1) uniqueAsGroups.size - 1 else domain.interAsLinks
        val intermediateAsCount = if (uniqueAsGroups.isNotEmpty()) {
            (uniqueAsGroups.size - 2).coerceAtLeast(0)
        } else {
            (uniqueLinks - 1).coerceAtLeast(0)
        }
        val totalLatencyMs = domain.totalLatencyMicros?.let { it / 1000 }
        val bottleneckBps = domain.bottleneckBandwidthKbps?.let { it * 1000 }
        val expirySecs = domain.expiry?.let { expiry ->
            val now = Instant.now()
            val seconds = Duration.between(now, expiry).seconds
            if (seconds > 0) seconds else null
        }

        return PathPreviewUiModel(
            fingerprint = domain.fingerprint,
            badges = badges,
            compactRoute = compactRoute,
            totalLatencyMs = totalLatencyMs,
            bottleneckBandwidthBps = bottleneckBps,
            interAsLinks = uniqueLinks,
            mtu = domain.mtu ?: 0,
            expirySeconds = expirySecs,
            isCurrent = false,
            isIntraAs = domain.isIntraAs,
            intermediateAsCount = intermediateAsCount,
            brokenSince = domain.brokenSince,
            blockReason = domain.blockReason,
        )
    }

    fun toPathDetails(
        domain: FlowPathDomain,
        badges: List<PathBadge>,
        source: String,
    ): PathDetailsUiModel {
        val totalLatencyMs = domain.totalLatencyMicros?.let { it / 1000 }
        val bottleneckBps = domain.bottleneckBandwidthKbps?.let { it * 1000 }
        val expirySecs = domain.expiry?.let { expiry ->
            val now = Instant.now()
            val seconds = Duration.between(now, expiry).seconds
            if (seconds > 0) seconds else null
        }

        val geoParts = domain.geo?.mapNotNull { g ->
            val clean = g.label?.replace("\n", ", ")?.trim()?.trimEnd(',')?.trim()
            clean?.takeIf { it.isNotEmpty() && (g.latitude != null && g.latitude != 0.0) && (g.longitude != null && g.longitude != 0.0) }
        } ?: emptyList()
        val geoSummary = if (geoParts.isEmpty()) "" else geoParts.joinToString(" → ")

        val uniqueAsGroups = groupInterfacesByAs(domain.interfaces)
        val hops = uniqueAsGroups.mapIndexed { groupIndex, group ->
            val latencyAtHop = group.indices.firstNotNullOfOrNull { domain.latencyMicros?.getOrNull(it) }?.let { it / 1000.0 }
            val bwAtHop = group.indices.firstNotNullOfOrNull { domain.bandwidthKbps?.getOrNull(it) }?.let { it * 1000 }
            val geoAtHop = group.indices.firstNotNullOfOrNull { domain.geo?.getOrNull(it) }
            val linkTypeAtHop = group.indices.firstNotNullOfOrNull { domain.linkType?.getOrNull(it) }
            val internalHopsAtHop = group.indices.firstNotNullOfOrNull { domain.internalHops?.getOrNull(it) }
            val notes = group.indices.firstNotNullOfOrNull { domain.notes?.getOrNull(it) }

            val role = when {
                groupIndex == 0 -> "Local AS"
                groupIndex == uniqueAsGroups.size - 1 -> "Destination AS"
                else -> "Transit"
            }

            val ingressIfId = if (groupIndex > 0) group.ifIds.firstOrNull() else null
            val egressIfId = if (groupIndex < uniqueAsGroups.size - 1) group.ifIds.lastOrNull() else null

            HopDetailUiModel(
                hopNumber = groupIndex + 1,
                isa = group.asId,
                ingressInterface = ingressIfId,
                egressInterface = egressIfId,
                latencyMs = latencyAtHop,
                bandwidthBps = bwAtHop,
                internalHops = internalHopsAtHop,
                location = geoAtHop?.label?.replace("\n", ", ")?.trim()?.trimEnd(',')?.trim()
                    ?.takeIf { it.isNotEmpty() && geoAtHop.latitude != null && geoAtHop.latitude != 0.0 && geoAtHop.longitude != null && geoAtHop.longitude != 0.0 },
                latitude = geoAtHop?.latitude,
                longitude = geoAtHop?.longitude,
                linkType = linkTypeAtHop,
                role = role,
                notes = notes,
            )
        }

        val validCoordinates = domain.geo?.filter {
            it.latitude != null && it.latitude != 0.0 && it.longitude != null && it.longitude != 0.0
        } ?: emptyList()

        val uniqueLinks = if (uniqueAsGroups.size > 1) uniqueAsGroups.size - 1 else domain.interAsLinks
        val fullRoute = if (uniqueAsGroups.isNotEmpty()) {
            uniqueAsGroups.joinToString(" → ") { it.asId }
        } else {
            domain.display ?: domain.fingerprint
        }

        return PathDetailsUiModel(
            fingerprint = domain.fingerprint,
            badges = badges,
            fullRoute = fullRoute,
            selectionSource = source,
            latencyMs = totalLatencyMs,
            bandwidthBps = bottleneckBps,
            interAsLinks = uniqueLinks,
            mtu = domain.mtu ?: 0,
            expirySeconds = expirySecs,
            geoSummary = geoSummary,
            hops = hops,
            geoCoordinates = validCoordinates,
            brokenSince = domain.brokenSince,
            blockReason = domain.blockReason,
        )
    }

    private data class AsHopGroup(
        val asId: String,
        val ifIds: List<Int?>,
        val indices: List<Int>,
    )

    private fun groupInterfacesByAs(interfaces: List<String>): List<AsHopGroup> {
        if (interfaces.isEmpty()) return emptyList()
        val result = mutableListOf<AsHopGroup>()
        var currentAs: String? = null
        var currentIfIds = mutableListOf<Int?>()
        var currentIndices = mutableListOf<Int>()

        interfaces.forEachIndexed { index, raw ->
            val asId = raw.substringBefore('#').trim()
            val ifId = if (raw.contains('#')) raw.substringAfter('#').trim().toIntOrNull() else null
            if (asId == currentAs) {
                currentIfIds.add(ifId)
                currentIndices.add(index)
            } else {
                if (currentAs != null) {
                    result.add(AsHopGroup(currentAs!!, currentIfIds, currentIndices))
                }
                currentAs = asId
                currentIfIds = mutableListOf(ifId)
                currentIndices = mutableListOf(index)
            }
        }
        if (currentAs != null) {
            result.add(AsHopGroup(currentAs!!, currentIfIds, currentIndices))
        }
        return result
    }

    private fun overrideBadge(fingerprint: String, state: FlowPathState): List<PathBadge> {
        if (state.overrideFingerprint != fingerprint) return emptyList()
        if (state.overrideState == OverrideState.ACTIVE) return listOf(PathBadge.OVERRIDE)
        return emptyList()
    }

    private fun deriveCompactRoute(uniqueAsGroups: List<AsHopGroup>, display: String?): String {
        if (uniqueAsGroups.isEmpty()) return display ?: ""
        if (uniqueAsGroups.size <= 3) return uniqueAsGroups.joinToString(" → ") { it.asId }
        val source = uniqueAsGroups.first().asId
        val dest = uniqueAsGroups.last().asId
        val intermediateCount = uniqueAsGroups.size - 2
        return "$source → $intermediateCount intermediate ASes → $dest"
    }

    private fun parseInstant(timestamp: String?): Instant? {
        if (timestamp == null) return null
        return try {
            Instant.parse(timestamp)
        } catch (_: Exception) {
            null
        }
    }
}
