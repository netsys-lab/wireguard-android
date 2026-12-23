package com.wireguard.android.model

import java.time.Instant

data class PathPreviewUiModel(
    val fingerprint: String,
    val badges: List<PathBadge>,
    val compactRoute: String,
    val totalLatencyMs: Long?,
    val bottleneckBandwidthBps: Long?,
    val interAsLinks: Int,
    val mtu: Int,
    val expirySeconds: Long?,
    val isCurrent: Boolean,
    val isIntraAs: Boolean,
    val intermediateAsCount: Int = (interAsLinks - 1).coerceAtLeast(0),
    val brokenSince: Instant? = null,
    val blockReason: String? = null,
)