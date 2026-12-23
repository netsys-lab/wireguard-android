/*
 * Copyright © 2026 SCIONtra / WireGuard Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.wireguard.android.util

import androidx.annotation.StringRes
import com.wireguard.android.Application
import com.wireguard.android.R
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.model.ScitraPolicyConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The policy or matcher input that a problem is about, with the text that explains how to fix it. */
enum class PolicyInput(@param:StringRes val message: Int) {
    ACL_RULE(R.string.error_policy_acl_rule),
    SEQUENCE(R.string.error_policy_sequence),
    SOURCE(R.string.error_matcher_source),
    DESTINATION_ISD_AS(R.string.error_matcher_isd_as),
    DESTINATION_IP(R.string.error_matcher_ip)
}

/** A policy problem, as worded by [PathPolicyParser.validateConfig] or by the tunnel engine. */
class PolicyProblem(text: String) {
    /** Zero-based position of the matcher, if the problem is in a matcher. */
    val matcherIndex: Int?

    /** Name of the policy, if the problem is in a policy. */
    val policyName: String?

    /** Zero-based position of the rule, for [PolicyInput.ACL_RULE]. */
    val aclIndex: Int?
    val input: PolicyInput?

    /** The text without the part that says which matcher or policy it is about. */
    val detail: String

    init {
        val engineMatcher = ENGINE_MATCHER.find(text)
        val appMatcher = APP_MATCHER.find(text)
        val policy = if (engineMatcher == null && appMatcher == null) POLICY.find(text) else null
        matcherIndex = engineMatcher?.groupValues?.get(1)?.toIntOrNull()
            ?: appMatcher?.groupValues?.get(1)?.toIntOrNull()?.minus(1)
        policyName = policy?.groupValues?.get(1)
        detail = (engineMatcher ?: appMatcher ?: policy)?.let { text.substring(it.range.last + 1) } ?: text
        aclIndex = ACL_RULE.find(detail)?.groupValues?.get(1)?.toIntOrNull()
        input = when {
            aclIndex != null -> PolicyInput.ACL_RULE
            detail.startsWith("invalid sequence") -> PolicyInput.SEQUENCE
            detail.startsWith("invalid source") -> PolicyInput.SOURCE
            detail.startsWith("invalid destination") ->
                if (": invalid IP " in detail) PolicyInput.DESTINATION_IP else PolicyInput.DESTINATION_ISD_AS
            else -> null
        }
    }

    private companion object {
        val ENGINE_MATCHER = Regex("""matcher\[(\d+)]: """)
        val APP_MATCHER = Regex("""Matcher #(\d+): """)
        val POLICY = Regex("""[Pp]olicy ["']([^"']+)["']: """)
        val ACL_RULE = Regex("""^invalid acl rule\[(\d+)]""")
    }
}

/** Asks the tunnel engine whether it accepts the policy; returns its error text, or null if it does. */
suspend fun ScitraPolicyConfig.engineError(): String? = withContext(Dispatchers.IO) {
    val backend = Application.getBackend() as? GoBackend ?: return@withContext null
    try {
        backend.validatePolicy(PathPolicyParser.serializeConfig(this@engineError))
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        e.message.orEmpty()
    }
}
