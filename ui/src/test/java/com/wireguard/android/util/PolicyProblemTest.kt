package com.wireguard.android.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PolicyProblemTest {

    @Test
    fun `engine acl problem names the policy and the rule`() {
        val problem = PolicyProblem("""validate policy syntax: policy "p1": invalid acl rule[2] "+ foo": hop predicate "foo": invalid ISD "foo"""")
        assertEquals("p1", problem.policyName)
        assertNull(problem.matcherIndex)
        assertEquals(PolicyInput.ACL_RULE, problem.input)
        assertEquals(2, problem.aclIndex)
    }

    @Test
    fun `engine sequence problem is not mistaken for an acl rule`() {
        val problem = PolicyProblem("""validate policy syntax: policy "p1": invalid sequence "acl rule[1]": parse hop predicate""")
        assertEquals(PolicyInput.SEQUENCE, problem.input)
        assertNull(problem.aclIndex)
    }

    @Test
    fun `engine destination problem tells the ip from the isd-as`() {
        val ip = PolicyProblem("""validate policy syntax: matcher[0]: invalid destination "[0-0,abc]:0": invalid IP "abc"""")
        assertEquals(0, ip.matcherIndex)
        assertEquals(PolicyInput.DESTINATION_IP, ip.input)

        val isdAs = PolicyProblem("""validate policy syntax: matcher[3]: invalid destination "foo": invalid IA "foo": bad""")
        assertEquals(3, isdAs.matcherIndex)
        assertEquals(PolicyInput.DESTINATION_ISD_AS, isdAs.input)
    }

    @Test
    fun `engine source problem is a source problem even for a bad ip`() {
        val problem = PolicyProblem("""validate policy syntax: matcher[1]: invalid source "1-1,abc": invalid IP "abc"""")
        assertEquals(PolicyInput.SOURCE, problem.input)
    }

    @Test
    fun `app wording counts matchers from one and keeps the explanation`() {
        val problem = PolicyProblem("Matcher #2: Targets undefined policy 'p9'.")
        assertEquals(1, problem.matcherIndex)
        assertNull(problem.policyName)
        assertNull(problem.input)
        assertEquals("Targets undefined policy 'p9'.", problem.detail)
    }

    @Test
    fun `app policy wording names the policy`() {
        val problem = PolicyProblem("Policy 'p1': Failover cycle p1 → p2 → p1.")
        assertEquals("p1", problem.policyName)
        assertEquals("Failover cycle p1 → p2 → p1.", problem.detail)
    }

    @Test
    fun `unknown wording is kept as it is`() {
        val problem = PolicyProblem("parse policy JSON: unexpected end")
        assertNull(problem.matcherIndex)
        assertNull(problem.policyName)
        assertNull(problem.input)
        assertEquals("parse policy JSON: unexpected end", problem.detail)
    }
}
