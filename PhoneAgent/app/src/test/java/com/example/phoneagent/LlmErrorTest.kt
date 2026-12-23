package com.example.phoneagent

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LlmErrorTest {
    @Test fun exhaustedQuotaIsNotLabeledAsGenericCredits() {
        val body = """{"error":{"message":"You exceeded your current quota, please check your plan and billing details."}}"""
        val message = providerErrorMessage(429, body)
        assertTrue(message.contains("quota for this API project/model"))
        assertFalse(message.contains("out of credits"))
    }

    @Test fun temporaryRateLimitDoesNotClaimTheAccountHasNoCredits() {
        val body = """{"error":{"message":"Rate limit exceeded: requests per minute."}}"""
        val message = providerErrorMessage(429, body)
        assertTrue(message.contains("rate limit"))
        assertFalse(message.contains("out of credits"))
    }

    @Test fun unknown429DoesNotAssumeTheBalanceIsZero() {
        val message = providerErrorMessage(429, """{"error":{"message":"Request limited"}}""")
        assertTrue(message.contains("does not prove"))
    }
}
