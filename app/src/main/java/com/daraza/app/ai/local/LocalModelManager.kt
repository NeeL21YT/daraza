package com.daraza.app.ai.local

import android.content.Context
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request

/** A downloadable model profile. No model bytes are packaged in Daraza. */
enum class LocalModelProfile(
    val id: String,
    val title: String,
    val tier: String,
    val minRamGb: Int,
    val repository: String,
    val modelCardUrl: String,
    val approximateSize: String,
) {
    GEMMA_270M(
        "gemma-3-270m-it",
        "Gemma 3 270M IT",
        "Lightweight",
        3,
        "unsloth/gemma-3-270m-it-GGUF",
        "https://huggingface.co/google/gemma-3-270m-it",
        "about 250 MB",
    ),
    QWEN_600M(
        "qwen3-0.6b",
        "Qwen3 0.6B",
        "Balanced",
        4,
        "Qwen/Qwen3-0.6B-GGUF",
        "https://huggingface.co/Qwen/Qwen3-0.6B",
        "about 640 MB",
    ),
    QWEN_1_7B(
        "qwen3-1.7b",
        "Qwen3 1.7B",
        "Advanced",
        6,
        "Qwen/Qwen3-1.7B-GGUF",
        "https://huggingface.co/Qwen/Qwen3-1.7B",
        "about 1.8 GB",
    ),
}

sealed interface LocalModelState {
    data object NotInstalled : LocalModelState
    data class Installed(val file: File, val bytes: Long) : LocalModelState
    data class Downloading(val received: Long, val total: Long?) : LocalModelState
    data class Failed(val message: String) : LocalModelState
}

/**
 * Downloads one selected GGUF artifact at a time into app-private storage.
 * The native runtime receives only the resulting app-private file path on demand.
 */
class LocalModelManager(context: Context, private val http: OkHttpClient = OkHttpClient()) {
    private val root = File(context.applicationContext.filesDir, "local-models").also(File::mkdirs)
    private val _states = MutableStateFlow(loadInstalledStates())
    val states: StateFlow<Map<LocalModelProfile, LocalModelState>> = _states.asStateFlow()
    private val cancelled = AtomicBoolean(false)

    suspend fun download(profile: LocalModelProfile) = withContext(Dispatchers.IO) {
        cancelled.set(false)
        val part = File(root, "${profile.id}.gguf.part")
        val target = File(root, "${profile.id}.gguf")
        try {
            val artifact = resolveArtifact(profile)
            var offset = part.takeIf(File::exists)?.length() ?: 0L
            val request = Request.Builder().url(artifact.url).apply {
                if (offset > 0) header("Range", "bytes=$offset-")
            }.build()
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) error("Model download failed (${response.code})")
                val append = offset > 0 && response.code == 206
                if (!append) { part.delete(); offset = 0L }
                val body = response.body ?: error("Model download returned no data")
                val total = artifact.size ?: response.header("Content-Length")?.toLongOrNull()?.let { it + offset }
                _states.value = _states.value + (profile to LocalModelState.Downloading(offset, total))
                RandomAccessFile(part, "rw").use { file ->
                    file.seek(offset)
                    body.byteStream().use { input ->
                        val buffer = ByteArray(BUFFER_SIZE)
                        var received = offset
                        while (true) {
                            if (cancelled.get()) error("Download cancelled")
                            val read = input.read(buffer)
                            if (read < 0) break
                            file.write(buffer, 0, read)
                            received += read
                            _states.value = _states.value + (profile to LocalModelState.Downloading(received, total))
                        }
                    }
                }
            }
            if (artifact.sha256 == null) error("The model host did not publish a checksum, so the download cannot be verified")
            if (sha256(part) != artifact.sha256.lowercase()) error("Model checksum verification failed")
            if (part.length() == 0L) error("Downloaded model is empty")
            if (!part.renameTo(target)) error("Could not finalize the downloaded model")
            _states.value = _states.value + (profile to LocalModelState.Installed(target, target.length()))
        } catch (e: Exception) {
            if (e.message != "Download cancelled") part.delete()
            _states.value = _states.value + (profile to LocalModelState.Failed(e.message ?: "Model download failed"))
        }
    }

    fun cancel() { cancelled.set(true) }

    /** Returns a verified installed model path, or null when the profile is unavailable. */
    fun installedFile(profile: LocalModelProfile): File? =
        (states.value[profile] as? LocalModelState.Installed)?.file?.takeIf { it.isFile && it.length() > 0L }

    suspend fun delete(profile: LocalModelProfile) = withContext(Dispatchers.IO) {
        cancelled.set(true)
        File(root, "${profile.id}.gguf").delete()
        File(root, "${profile.id}.gguf.part").delete()
        _states.value = _states.value + (profile to LocalModelState.NotInstalled)
    }

    private fun resolveArtifact(profile: LocalModelProfile): Artifact {
        val request = Request.Builder().url("https://huggingface.co/api/models/${profile.repository}?blobs=true").build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("Could not read the model file list (${response.code})")
            val json = Json.parseToJsonElement(response.body?.string() ?: error("Empty model file list")).jsonObject
            val sibling = json["siblings"]?.jsonArray.orEmpty().mapNotNull { it.jsonObject["rfilename"]?.toString()?.trim('"') }
                .filter { it.endsWith(".gguf", ignoreCase = true) }
                .sortedWith(compareByDescending<String> { it.contains("Q4_K_M", ignoreCase = true) }.thenBy { it })
                .firstOrNull() ?: error("No GGUF artifact is published for ${profile.title}")
            val siblingObject = json["siblings"]?.jsonArray.orEmpty().map { it.jsonObject }.firstOrNull { it["rfilename"]?.toString()?.trim('"') == sibling }
            val sha = siblingObject?.get("lfs")?.jsonObject?.get("sha256")?.jsonPrimitive?.content
            val size = siblingObject?.get("size")?.jsonPrimitive?.content?.toLongOrNull()
            return Artifact("https://huggingface.co/${profile.repository}/resolve/main/${sibling}?download=true", sha, size)
        }
    }

    private fun loadInstalledStates(): Map<LocalModelProfile, LocalModelState> = LocalModelProfile.entries.associateWith { profile ->
        File(root, "${profile.id}.gguf").takeIf { it.isFile && it.length() > 0 }?.let { LocalModelState.Installed(it, it.length()) } ?: LocalModelState.NotInstalled
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(BUFFER_SIZE)
            while (true) { val count = input.read(buffer); if (count < 0) break; digest.update(buffer, 0, count) }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private data class Artifact(val url: String, val sha256: String?, val size: Long?)

    private companion object { const val BUFFER_SIZE = 64 * 1024 }
}
