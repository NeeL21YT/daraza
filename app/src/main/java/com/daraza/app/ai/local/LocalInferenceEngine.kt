package com.daraza.app.ai.local

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

internal object NativeLlama {
    init { System.loadLibrary("daraza_llama") }
    external fun nativeAvailable(): Boolean
    external fun nativeInit()
    external fun nativeLoad(path: String, contextSize: Int, threads: Int): Int
    external fun nativeGenerate(systemPrompt: String, userPrompt: String, maxTokens: Int): String?
    external fun nativeCancel()
    external fun nativeUnload()
    external fun nativeShutdown()
}

sealed interface LocalInferenceState {
    data object Unavailable : LocalInferenceState
    data object Uninitialized : LocalInferenceState
    data object Loading : LocalInferenceState
    data class Ready(val model: LocalModelProfile, val path: File) : LocalInferenceState
    data object Generating : LocalInferenceState
    data object Unloading : LocalInferenceState
    data class Failed(val message: String) : LocalInferenceState
}

data class LocalInferenceCapability(val supported: Boolean, val reason: String? = null)

/** Optional local text generation. It never owns financial state or calls Room. */
class LocalInferenceEngine(context: Context) : AutoCloseable {
    private val appContext = context.applicationContext
    private val memory = appContext.getSystemService(ActivityManager::class.java)
    private val _state = MutableStateFlow<LocalInferenceState>(LocalInferenceState.Uninitialized)
    val state: StateFlow<LocalInferenceState> = _state.asStateFlow()
    private var loaded: LocalModelProfile? = null
    private var loadedFile: File? = null
    private var initialized = false

    suspend fun load(profile: LocalModelProfile, file: File): Result<Unit> = withContext(Dispatchers.Default) {
        val capability = capability(profile)
        if (!capability.supported) {
            _state.value = LocalInferenceState.Failed(capability.reason ?: "Device cannot run this model")
            return@withContext Result.failure(IllegalStateException(capability.reason))
        }
        if (!file.isFile || file.length() <= 0L) {
            _state.value = LocalInferenceState.Failed("Installed model file is missing or empty")
            return@withContext Result.failure(IllegalArgumentException("Invalid model path"))
        }
        _state.value = LocalInferenceState.Loading
        try {
            if (!initialized) { NativeLlama.nativeInit(); initialized = true }
            if (loaded != null) NativeLlama.nativeUnload()
            val result = NativeLlama.nativeLoad(file.absolutePath, CONTEXT_TOKENS, threadCount())
            if (result != 0) error("llama.cpp could not load the model (native error $result)")
            loaded = profile
            loadedFile = file
            _state.value = LocalInferenceState.Ready(profile, file)
            Result.success(Unit)
        } catch (e: Exception) {
            loaded = null
            loadedFile = null
            _state.value = LocalInferenceState.Failed(e.message ?: "Local model load failed")
            Result.failure(e)
        }
    }

    suspend fun generate(systemPrompt: String, userPrompt: String, maxTokens: Int = 256): Result<String> = withContext(Dispatchers.Default) {
        val profile = loaded ?: return@withContext Result.failure(IllegalStateException("No local model is loaded"))
        val path = loadedFile ?: File("")
        _state.value = LocalInferenceState.Generating
        try {
            val text = NativeLlama.nativeGenerate(systemPrompt, userPrompt, maxTokens)
                ?: error("Local generation failed or was cancelled")
            _state.value = loaded?.let { LocalInferenceState.Ready(it, loadedFile ?: path) } ?: LocalInferenceState.Uninitialized
            Result.success(text)
        } catch (e: CancellationException) {
            NativeLlama.nativeCancel()
            _state.value = loaded?.let { LocalInferenceState.Ready(it, loadedFile ?: path) } ?: LocalInferenceState.Uninitialized
            throw e
        } catch (e: Exception) {
            Log.e("LocalInferenceEngine", "Local generation failed for ${profile.id}", e)
            _state.value = loaded?.let { LocalInferenceState.Ready(it, loadedFile ?: path) } ?: LocalInferenceState.Uninitialized
            Result.failure(e)
        }
    }

    fun cancel() { NativeLlama.nativeCancel() }

    suspend fun unload() = withContext(Dispatchers.Default) {
        if (loaded != null) {
            _state.value = LocalInferenceState.Unloading
            NativeLlama.nativeUnload()
            loaded = null
            loadedFile = null
        }
        _state.value = LocalInferenceState.Uninitialized
    }

    fun capability(profile: LocalModelProfile): LocalInferenceCapability {
        if (!Build.SUPPORTED_ABIS.any { it == "arm64-v8a" || it == "x86_64" }) {
            return LocalInferenceCapability(false, "This device ABI is not supported by the local runtime")
        }
        if (memory?.isLowRamDevice == true) return LocalInferenceCapability(false, "Android reports this as a low-RAM device")
        val ramGb = memory?.memoryClass?.div(1024) ?: 0
        if (ramGb > 0 && ramGb < profile.minRamGb) {
            return LocalInferenceCapability(false, "This model targets devices with at least ${profile.minRamGb}GB RAM")
        }
        return LocalInferenceCapability(true)
    }

    override fun close() {
        if (initialized) { NativeLlama.nativeShutdown(); initialized = false }
        loaded = null
        loadedFile = null
        _state.value = LocalInferenceState.Uninitialized
    }

    private fun threadCount(): Int = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
    private companion object { const val CONTEXT_TOKENS = 2048 }
}
