package com.notcherry.lfm3pocket

import android.app.ActivityManager
import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.util.function.Consumer

private val Context.inferencePreferences by preferencesDataStore(
    name="inference_settings",corruptionHandler=ReplaceFileCorruptionHandler { emptyPreferences() },
)

/** One application-scoped DataStore instance; UI operations are asynchronous and atomic. */
class InferenceSettingsStore(context: Context) {
    private val context: Context = context.applicationContext
    private val store=this.context.inferencePreferences
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private val contextKey=intPreferencesKey("context")
    private val threadsKey=intPreferencesKey("threads")
    private val maxKey=intPreferencesKey("max_tokens")
    private val promptLookupKey=booleanPreferencesKey("prompt_lookup")
    private val reasoningLevelKey=stringPreferencesKey("reasoning_level")
    private val gpuOffloadKey=booleanPreferencesKey("gpu_offload")
    private val gpuBackendKey=stringPreferencesKey("gpu_backend")
    private val threadsInitializedKey=booleanPreferencesKey("threads_initialized")
    fun load(success: Consumer<InferenceSettings>,failure: Consumer<String>) {
        scope.launch {
            try {
                val p=store.data.first()
                // Context/threads/response are automatic (no limit settings);
                // persisted values from older versions are ignored on load.
                val am = context.getSystemService(ActivityManager::class.java)
                val totalRam = am?.let {
                    val info = ActivityManager.MemoryInfo()
                    it.getMemoryInfo(info)
                    info.totalMem
                } ?: 0L
                val gpuBackend = p[gpuBackendKey]?.let { GpuBackend.fromWire(it) }
                    ?: GpuBackend.fromLegacyToggle(p[gpuOffloadKey] ?: InferenceSettings.DEFAULT.gpuOffload)
                val settings = InferenceSettings.automatic(
                    totalRam,
                    CpuTopology.recommendedDecodeThreads(),
                    p[promptLookupKey] ?: InferenceSettings.DEFAULT.promptLookup,
                    ReasoningLevel.fromWire(p[reasoningLevelKey]),
                    gpuBackend,
                )
                success.accept(settings)
            } catch(e: Exception) {
                if(e is CancellationException)throw e
                failure.accept(e.message?:"Cannot read local settings")
            }
        }
    }
    fun save(settings: InferenceSettings,success: Runnable,failure: Consumer<String>) {
        scope.launch {
            try {
                store.edit { p->
                    p[contextKey]=settings.contextTokens
                    p[threadsKey]=settings.threads
                    p[maxKey]=settings.maxTokens
                    p[promptLookupKey]=settings.promptLookup
                    p[reasoningLevelKey]=settings.reasoningLevel.wireName()
                    p[gpuBackendKey]=settings.gpuBackend.wireName()
                    p[gpuOffloadKey]=settings.gpuBackend == GpuBackend.VULKAN
                    p[threadsInitializedKey]=true
                }
                success.run()
            } catch(e: Exception) {
                if(e is CancellationException)throw e
                failure.accept(e.message?:"Cannot save local settings")
            }
        }
    }
    fun close(){scope.cancel()}
}
