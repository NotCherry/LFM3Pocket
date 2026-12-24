package com.notcherry.lfm3pocket.dictation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelPackRegistryTest {

    @Test
    fun `registry covers all dictation and chat voice packs with valid metadata`() {
        assertTrue(ModelPackRegistry.allPacks.size >= 7)
        ModelPackRegistry.allPacks.forEach { pack ->
            assertTrue(pack.id.isNotBlank())
            assertTrue(pack.displayName.isNotBlank())
            assertTrue(pack.capabilities.isNotEmpty())
            assertTrue(pack.licenseLabel.isNotBlank())
        }
        assertTrue(ModelPackRegistry.chatCapablePacks().any { it.id == ModelPackRegistry.ID_OMNI_AUDIO })
        assertTrue(ModelPackRegistry.chatCapablePacks().any { it.id == ModelPackRegistry.ID_TSTT_ACCURATE })
    }

    @Test
    fun `nemotron only satisfies polish without recommending parakeet download`() {
        val status = DictationAsrStatus(nemotronLiveAsrReady = true, nemotronOfflineFallbackActive = true)
        val covered = ModelPackRegistry.installedCoveringLanguage("pl-PL", status)
        assertNotNull(covered)
        assertEquals(ModelPackRegistry.ID_NEMOTRON_LIVE_ASR, covered!!.id)
        assertNull(DictationRecommendedPack.neededDownloadFor("pl-PL", status))
    }

    @Test
    fun `english only tstt does not satisfy polish`() {
        val status = DictationAsrStatus(tsttAccurateReady = true, tsttReady = true)
        assertNull(ModelPackRegistry.installedCoveringLanguage("pl-PL", status))
        assertEquals(
            RecommendedDictationPack.PARAKEET_V3,
            DictationRecommendedPack.neededDownloadFor("pl-PL", status),
        )
    }

    @Test
    fun `live diarizer declares explicit dependency on nemotron live asr`() {
        val liveDiar = ModelPackRegistry.byId(ModelPackRegistry.ID_DIAR_LIVE)
        assertNotNull(liveDiar)
        assertEquals(ModelPackRegistry.ID_NEMOTRON_LIVE_ASR, liveDiar!!.requiresPackId)
        assertTrue(liveDiar.isExperimental)
        assertFalse(liveDiar.capabilities.contains(ModelCapability.OFFLINE_DIARIZATION))
    }

    @Test
    fun `underscore locale tags and empty status resolve expected recommendation`() {
        val empty = DictationAsrStatus()
        assertEquals(
            RecommendedDictationPack.PARAKEET_V3,
            DictationRecommendedPack.neededDownloadFor("pl_PL", empty),
        )
        assertEquals(
            RecommendedDictationPack.TSTT_ACCURATE,
            DictationRecommendedPack.neededDownloadFor("en_US", empty),
        )
        assertFalse(ModelPackRegistry.isInstalled(ModelPackRegistry.ID_OMNI_AUDIO, empty))
    }

    @Test
    fun `english tiny and nemotron satisfy english locale without pushing download`() {
        val withTiny = DictationAsrStatus(tsttTinyReady = true, tsttReady = true)
        assertNull(DictationRecommendedPack.neededDownloadFor("en-US", withTiny))
        val withNemotron = DictationAsrStatus(nemotronLiveAsrReady = true)
        assertNull(DictationRecommendedPack.neededDownloadFor("en-US", withNemotron))
    }
}
