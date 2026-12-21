package com.daraza.app.ai.local

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import com.daraza.app.ai.provider.AiProviderSettings
import com.daraza.app.ai.provider.AiSettings
import com.daraza.app.ai.provider.ChatProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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

enum class LocalCapabilityIssue { UNSUPPORTED_ABI, LOW_RAM_FLAG, INSUFFICIENT_RAM }

data class DeviceAiCapability(
    val totalRamMb: Long,
    val isLowRamDevice: Boolean,
    val supportedAbi: Boolean,
    val cpuCores: Int,
) {
    /** Approximate marketed RAM tier in GB, accounting for Android kernel/GPU reservations. */
    val effectiveRamGb: Int
        get() = when {
            totalRamMb <= 0L -> 0
            totalRamMb >= 7_000L -> 8
            totalRamMb >= 5_200L -> 6
            totalRamMb >= 3_300L -> 4
            totalRamMb >= 2_300L -> 3
            else -> (totalRamMb / 1024L).toInt().coerceAtLeast(1)
        }
}

data class LocalInferenceCapability(
    val supported: Boolean,
    val reason: String? = null,
    val issue: LocalCapabilityIssue? = null,
    val requiredRamGb: Int? = null,
    val detectedRamGb: Int? = null,
)

data class LocalModelRecommendation(
    val capability: DeviceAiCapability,
    val recommendedProfile: LocalModelProfile?,
    val supportsLocalInference: Boolean,
    val issue: LocalCapabilityIssue? = null,
    val reason: String? = null,
)

/** Optional local text generation. It never owns financial state or calls Room. */
class LocalInferenceEngine(
    context: Context,
    private val capabilityOverride: (() -> DeviceAiCapability)? = null,
) : AutoCloseable {
    private val appContext = context.applicationContext
    private val memory = appContext.getSystemService(ActivityManager::class.java)
    private val _state = MutableStateFlow<LocalInferenceState>(LocalInferenceState.Uninitialized)
    val state: StateFlow<LocalInferenceState> = _state.asStateFlow()
    private val loadMutex = Mutex()
    @Volatile private var startupRestoreCancelled = false
    private var loaded: LocalModelProfile? = null
    private var loadedFile: File? = null
    private var initialized = false

    suspend fun load(profile: LocalModelProfile, file: File): Result<Unit> = loadMutex.withLock {
        startupRestoreCancelled = true
        nativeMutex.withLock { loadLocked(profile, file) }
    }

    /**
     * Loads the remembered local model on app launch (or when resuming Local AI) without disturbing user-unloaded state.
     * Protected by [loadMutex], so concurrent startup and message-send callers await the same load instead of racing.
     */
    suspend fun restoreSavedModel(
        manager: LocalModelManager,
        settings: AiProviderSettings,
    ): Result<LocalModelProfile?> = loadMutex.withLock {
        if (startupRestoreCancelled) return@withLock Result.success(null)
        val currentState = _state.value
        if (currentState is LocalInferenceState.Ready) return@withLock Result.success(currentState.model)
        if (currentState is LocalInferenceState.Generating) return@withLock Result.success(loaded)
        val cfg = settings.current()
        val candidate = selectSavedModelCandidate(cfg, ::capability) { profile ->
            manager.installedFile(profile) != null
        } ?: return@withLock Result.success(null)
        val file = manager.installedFile(candidate) ?: return@withLock Result.success(null)
        nativeMutex.withLock { loadLocked(candidate, file) }.map { candidate }.also { res ->
            if (res.isSuccess && (cfg.activeLocalModelId != candidate.id || cfg.localModelAutoLoadDisabled)) {
                settings.setActiveLocalModelId(candidate.id, disableAutoLoad = false)
            }
        }
    }

    private suspend fun loadLocked(profile: LocalModelProfile, file: File): Result<Unit> = withContext(Dispatchers.Default) {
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

    suspend fun unload() = loadMutex.withLock {
        startupRestoreCancelled = true
        nativeMutex.withLock {
            withContext(Dispatchers.Default) {
                if (loaded != null) {
                    _state.value = LocalInferenceState.Unloading
                    NativeLlama.nativeUnload()
                    loaded = null
                    loadedFile = null
                }
                _state.value = LocalInferenceState.Uninitialized
            }
        }
    }

    fun deviceCapability(): DeviceAiCapability {
        capabilityOverride?.let { return it() }
        val info = ActivityManager.MemoryInfo()
        memory?.getMemoryInfo(info)
        val totalRamMb = if (info.totalMem > 0L) info.totalMem / (1024L * 1024L) else 0L
        val supportedAbi = Build.SUPPORTED_ABIS.any { it == "arm64-v8a" || it == "x86_64" }
        return DeviceAiCapability(
            totalRamMb = totalRamMb,
            isLowRamDevice = memory?.isLowRamDevice == true,
            supportedAbi = supportedAbi,
            cpuCores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1),
        )
    }

    fun capability(profile: LocalModelProfile): LocalInferenceCapability =
        evaluateCapability(profile, deviceCapability())

    fun recommendation(): LocalModelRecommendation =
        recommendModel(deviceCapability())

    override fun close() {
        if (initialized) { NativeLlama.nativeShutdown(); initialized = false }
        loaded = null
        loadedFile = null
        _state.value = LocalInferenceState.Uninitialized
    }

    private fun threadCount(): Int = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
    companion object {
        private const val CONTEXT_TOKENS = 2048
        private val nativeMutex = Mutex()

        /** Evaluates whether [profile] can safely load on a device with [capability]. */
        fun evaluateCapability(profile: LocalModelProfile, capability: DeviceAiCapability): LocalInferenceCapability {
            if (!capability.supportedAbi) {
                return LocalInferenceCapability(
                    supported = false,
                    reason = "This device CPU ABI is not supported by the local runtime",
                    issue = LocalCapabilityIssue.UNSUPPORTED_ABI,
                )
            }
            if (capability.isLowRamDevice) {
                return LocalInferenceCapability(
                    supported = false,
                    reason = "Android reports this as a low-RAM device",
                    issue = LocalCapabilityIssue.LOW_RAM_FLAG,
                )
            }
            val detectedGb = capability.effectiveRamGb
            if (detectedGb in 1 until profile.minRamGb) {
                return LocalInferenceCapability(
                    supported = false,
                    reason = "Needs at least ${profile.minRamGb} GB RAM (detected ~${detectedGb} GB)",
                    issue = LocalCapabilityIssue.INSUFFICIENT_RAM,
                    requiredRamGb = profile.minRamGb,
                    detectedRamGb = detectedGb,
                )
            }
            return LocalInferenceCapability(
                supported = true,
                detectedRamGb = detectedGb.takeIf { it > 0 },
            )
        }

        /** Picks the best supported on-device model profile for [capability], or null when unsupported. */
        fun recommendModel(capability: DeviceAiCapability): LocalModelRecommendation {
            val supported = LocalModelProfile.entries.filter { evaluateCapability(it, capability).supported }
            if (supported.isEmpty()) {
                val blocker = evaluateCapability(LocalModelProfile.GEMMA_270M, capability)
                return LocalModelRecommendation(
                    capability = capability,
                    recommendedProfile = null,
                    supportsLocalInference = false,
                    issue = blocker.issue,
                    reason = blocker.reason,
                )
            }
            val best = when {
                LocalModelProfile.QWEN_1_7B in supported && capability.cpuCores >= 4 -> LocalModelProfile.QWEN_1_7B
                LocalModelProfile.QWEN_600M in supported -> LocalModelProfile.QWEN_600M
                else -> LocalModelProfile.GEMMA_270M
            }
            return LocalModelRecommendation(
                capability = capability,
                recommendedProfile = best,
                supportsLocalInference = true,
            )
        }

        /** Picks which installed supported model should auto-load on startup, honoring manual unload. */
        fun selectSavedModelCandidate(
            settings: AiSettings,
            capability: (LocalModelProfile) -> LocalInferenceCapability,
            isInstalled: (LocalModelProfile) -> Boolean,
        ): LocalModelProfile? {
            if (settings.chatProvider != ChatProvider.LOCAL) return null
            val saved = settings.activeLocalModelId?.let { id -> LocalModelProfile.entries.firstOrNull { it.id == id } }
            val candidate = when {
                saved != null -> saved
                settings.localModelAutoLoadDisabled -> null
                else -> LocalModelProfile.entries.reversed().firstOrNull { p ->
                    capability(p).supported && isInstalled(p)
                }
            } ?: return null
            return candidate.takeIf { capability(it).supported && isInstalled(it) }
        }
    }
}
