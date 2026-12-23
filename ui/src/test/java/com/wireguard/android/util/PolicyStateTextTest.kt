package com.wireguard.android.util

import com.wireguard.android.R
import com.wireguard.android.model.FlowPathDomain
import com.wireguard.android.model.OverrideState
import com.wireguard.android.model.PathSectionState
import com.wireguard.android.model.PolicyState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class PolicyStateTextTest {
    private fun section(policy: PolicyState, override: OverrideState = OverrideState.INACTIVE) =
        PathSectionState.Ready(
            paths = emptyList(),
            effectiveFingerprint = null,
            overrideState = override,
            overrideFingerprint = null,
            policyState = policy,
            policyName = "p",
            effectivePath = null,
            quickCandidates = emptyList(),
        )

    @Test
    fun everyPolicyStateHasItsBadgeAndDescription() {
        val expected = mapOf(
            PolicyState.UNKNOWN to (null to null),
            PolicyState.NONE to (null to null),
            PolicyState.DEFAULT to (R.string.recommended to R.string.policy_default_description),
            PolicyState.CONFIGURED to (R.string.recommended to R.string.policy_configured_description),
            PolicyState.FAILOVER to (R.string.policy_failover_badge to R.string.policy_failover_description),
            PolicyState.BLOCKED to (R.string.policy_blocked_badge to R.string.policy_blocked_description),
        )
        assertEquals(PolicyState.entries.toSet(), expected.keys)
        expected.forEach { (state, texts) ->
            assertEquals(state.name, texts, section(state).policyBadge() to section(state).policyDescription())
        }
    }

    @Test
    fun activeManualPathIsUsedEvenIfThePolicyBlocks() {
        val section = section(PolicyState.BLOCKED, OverrideState.ACTIVE)
        assertFalse(section.isBlocked)
        assertEquals(R.string.per_flow_override_active, section.policyBadge())
        assertEquals(R.string.override_active_description, section.policyDescription())
        assertNull(section.policyBadgeTint())
    }

    @Test
    fun brokenManualPathIsNotDescribedAsGone() {
        val gone = section(PolicyState.DEFAULT, OverrideState.STALE).copy(overrideFingerprint = "fp")
        assertEquals(R.string.override_unavailable_description, gone.policyDescription())

        val path = FlowPathDomain(
            fingerprint = "fp", interfaces = emptyList(), brokenSince = Instant.parse("2026-12-21T14:03:07Z"),
        )
        val broken = gone.copy(paths = listOf(FlowPathUiMapper.toPreview(path, emptyList())))
        assertEquals(R.string.override_broken_description, broken.policyDescription())
        assertEquals(R.string.override_unavailable, broken.policyBadge())
    }

    @Test
    fun unavailableManualPathDoesNotHideThatThePolicyBlocks() {
        val section = section(PolicyState.BLOCKED, OverrideState.STALE)
        assertTrue(section.isBlocked)
        assertEquals(R.string.policy_blocked_badge, section.policyBadge())
        assertEquals(R.string.policy_blocked_description, section.policyDescription())
        assertEquals(R.color.scitra_error, section.policyBadgeTint())
        assertEquals(R.string.override_unavailable, section(PolicyState.FAILOVER, OverrideState.STALE).policyBadge())
    }
}
