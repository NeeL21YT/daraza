package com.daraza.app.ai.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalModelCapabilityTest {

    @Test fun `low ram or sub 3gb device disables all local models and offers none`() {
        val twoGb = DeviceAiCapability(totalRamMb = 1850L, isLowRamDevice = false, supportedAbi = true, cpuCores = 4)
        val rec = LocalInferenceEngine.recommendModel(twoGb)
        assertFalse(rec.supportsLocalInference)
        assertNull(rec.recommendedProfile)
        assertEquals(LocalCapabilityIssue.INSUFFICIENT_RAM, rec.issue)
        LocalModelProfile.entries.forEach { profile ->
            assertFalse(LocalInferenceEngine.evaluateCapability(profile, twoGb).supported)
        }

        val lowRamFlag = DeviceAiCapability(totalRamMb = 4096L, isLowRamDevice = true, supportedAbi = true, cpuCores = 8)
        val lowRec = LocalInferenceEngine.recommendModel(lowRamFlag)
        assertFalse(lowRec.supportsLocalInference)
        assertEquals(LocalCapabilityIssue.LOW_RAM_FLAG, lowRec.issue)

        val badAbi = DeviceAiCapability(totalRamMb = 8192L, isLowRamDevice = false, supportedAbi = false, cpuCores = 8)
        val abiRec = LocalInferenceEngine.recommendModel(badAbi)
        assertFalse(abiRec.supportsLocalInference)
        assertEquals(LocalCapabilityIssue.UNSUPPORTED_ABI, abiRec.issue)
    }

    @Test fun `3gb device recommends lightweight gemma and disables larger models`() {
        val threeGb = DeviceAiCapability(totalRamMb = 3008L, isLowRamDevice = false, supportedAbi = true, cpuCores = 4)
        val rec = LocalInferenceEngine.recommendModel(threeGb)
        assertTrue(rec.supportsLocalInference)
        assertEquals(3, threeGb.effectiveRamGb)
        assertEquals(LocalModelProfile.GEMMA_270M, rec.recommendedProfile)
        assertTrue(LocalInferenceEngine.evaluateCapability(LocalModelProfile.GEMMA_270M, threeGb).supported)
        assertFalse(LocalInferenceEngine.evaluateCapability(LocalModelProfile.QWEN_600M, threeGb).supported)
        assertFalse(LocalInferenceEngine.evaluateCapability(LocalModelProfile.QWEN_1_7B, threeGb).supported)
    }

    @Test fun `4gb device recommends balanced qwen and disables 1_7b`() {
        val fourGb = DeviceAiCapability(totalRamMb = 3750L, isLowRamDevice = false, supportedAbi = true, cpuCores = 8)
        val rec = LocalInferenceEngine.recommendModel(fourGb)
        assertTrue(rec.supportsLocalInference)
        assertEquals(4, fourGb.effectiveRamGb)
        assertEquals(LocalModelProfile.QWEN_600M, rec.recommendedProfile)
        assertTrue(LocalInferenceEngine.evaluateCapability(LocalModelProfile.GEMMA_270M, fourGb).supported)
        assertTrue(LocalInferenceEngine.evaluateCapability(LocalModelProfile.QWEN_600M, fourGb).supported)
        assertFalse(LocalInferenceEngine.evaluateCapability(LocalModelProfile.QWEN_1_7B, fourGb).supported)
    }

    @Test fun `6gb and 8gb devices recommend qwen 1_7b and enable all models`() {
        val eightGb = DeviceAiCapability(totalRamMb = 7307L, isLowRamDevice = false, supportedAbi = true, cpuCores = 8)
        val rec = LocalInferenceEngine.recommendModel(eightGb)
        assertTrue(rec.supportsLocalInference)
        assertEquals(8, eightGb.effectiveRamGb)
        assertEquals(LocalModelProfile.QWEN_1_7B, rec.recommendedProfile)
        LocalModelProfile.entries.forEach { profile ->
            assertTrue(LocalInferenceEngine.evaluateCapability(profile, eightGb).supported)
        }
    }
}

