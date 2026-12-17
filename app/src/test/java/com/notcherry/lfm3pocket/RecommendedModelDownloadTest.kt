package com.notcherry.lfm3pocket

import android.content.SharedPreferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.lang.reflect.Proxy
import java.net.UnknownHostException

class RecommendedModelDownloadTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Before
    fun setUp() {
        RecommendedModelDownload.resetForTests()
        ModelLibraryStore.clearCacheForTests()
    }

    @After
    fun tearDown() {
        RecommendedModelDownload.resetForTests()
    }

    @Test
    fun classifyMapsFailuresToRepairKinds() {
        val kinds = listOf(
            PackChecksumException("m.gguf") to RecommendedModelDownload.ErrorKind.CHECKSUM,
            PackInterruptedException("m.gguf") to RecommendedModelDownload.ErrorKind.INTERRUPTED,
            PackHttpException(503, "m.gguf") to RecommendedModelDownload.ErrorKind.HTTP,
            UnknownHostException("huggingface.co") to RecommendedModelDownload.ErrorKind.NETWORK,
            IOException("No space left on device") to RecommendedModelDownload.ErrorKind.SPACE,
            IOException("boom") to RecommendedModelDownload.ErrorKind.UNKNOWN,
        )
        for ((error, kind) in kinds) {
            assertEquals(kind, RecommendedModelDownload.classify(error).kind)
        }
        assertEquals("503", RecommendedModelDownload.classify(PackHttpException(503, "m")).detail)
    }

    @Test
    fun registerDownloadedModelPairsProjectorAndSetsDefault() {
        val dir = folder.newFolder("models")
        val variant = RecommendedModelManifest.OMNI_Q4_K_M
        val modelFile = File(dir, variant.modelFile.fileName).apply { writeBytes(ByteArray(8)) }
        val projectorFile = File(dir, variant.projectorFile?.fileName ?: "mmproj.gguf")
            .apply { writeBytes(ByteArray(4)) }
        val store = ModelLibraryStore(fakePreferences())
        val modelId = RecommendedModelDownloadTask.registerDownloadedModel(
            store, variant, modelFile, projectorFile, nowMs = 42L,
        )
        val snapshot = store.snapshot()
        val model = snapshot.findModelById(modelId)
        assertTrue(model != null)
        assertEquals(modelId, snapshot.defaultModel()?.id)
        assertEquals(variant.displayName, model?.displayName)
        val projector = snapshot.resolveEffectiveProjector(model)
        assertEquals(projectorFile.absolutePath, projector?.pathOrUri)
        assertEquals(
            ModelLibraryStore.ProjectorPreference.EXPLICIT,
            model?.projectorPreference,
        )

        val textVariant = RecommendedModelManifest.TEXT_QAD_Q4_0
        val textFile = File(dir, textVariant.modelFile.fileName)
            .apply { writeBytes(ByteArray(8)) }
        val textId = RecommendedModelDownloadTask.registerDownloadedModel(
            store, textVariant, textFile, projectorFile = null, nowMs = 43L,
        )
        val textModel = store.snapshot().findModelById(textId)
        assertEquals(textId, store.snapshot().defaultModel()?.id)
        assertEquals(
            ModelLibraryStore.ProjectorPreference.AUTO,
            textModel?.projectorPreference,
        )
    }

    /** Map-backed SharedPreferences via dynamic proxy (string values only). */
    private fun fakePreferences(): SharedPreferences {
        val values = HashMap<String, String?>()
        val editor = Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(SharedPreferences.Editor::class.java),
        ) { proxy, method, args ->
            when (method.name) {
                "putString" -> values[args[0] as String] = args[1] as String?
                "remove" -> values.remove(args[0] as String)
                "clear" -> values.clear()
                "commit" -> return@newProxyInstance true
                "apply" -> return@newProxyInstance null
            }
            proxy
        } as SharedPreferences.Editor
        return Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(SharedPreferences::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getString" -> values[args[0] as String] ?: args[1]
                "getAll" -> HashMap(values)
                "contains" -> values.containsKey(args[0] as String)
                "edit" -> editor
                else -> args?.getOrNull(1)
            }
        } as SharedPreferences
    }
}
