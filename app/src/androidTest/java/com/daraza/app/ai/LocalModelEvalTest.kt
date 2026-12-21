package com.daraza.app.ai

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Debug
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.daraza.app.DarazaApplication
import com.daraza.app.ai.intent.IntentParser
import com.daraza.app.ai.intent.IntentSchema
import com.daraza.app.ai.intent.ParseOutcome
import com.daraza.app.ai.local.DeviceAiCapability
import com.daraza.app.ai.local.LocalConversationProvider
import com.daraza.app.ai.local.LocalInferenceEngine
import com.daraza.app.ai.local.LocalModelManager
import com.daraza.app.ai.local.LocalModelProfile
import com.daraza.app.ai.provider.AiChatMessage
import com.daraza.app.ai.provider.AiResult
import com.daraza.app.ai.provider.ChatOptions
import com.daraza.app.ai.provider.ChatRole
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * OPT-IN recorder, not part of the normal pass/fail run: it needs downloaded GGUF models and minutes of CPU.
 * Run it with `-e class com.daraza.app.ai.LocalModelEvalTest -e models gemma-3-270m-it,qwen3-0.6b,qwen3-1.7b`
 * through `adb shell am instrument` (never through Gradle's connected task, which uninstalls the app).
 *
 * Captures dataset version, exact GGUF quantization artifact name, hardware/Android environment, inference settings,
 * raw model replies, median/p95 latencies, peak memory, timeouts, and crashes into `eval-<model>.json`.
 */
class LocalModelEvalTest {
    @Test fun recordRealModelAnswers() {
        val args = InstrumentationRegistry.getArguments()
        val wanted = args.getString("models")?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        assumeTrue("pass -e models <ids> to run the recorder", wanted.isNotEmpty())
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val appEngine = (ctx.applicationContext as? DarazaApplication)?.container?.localInferenceEngine
        runBlocking { appEngine?.unload() }
        val manager = LocalModelManager(ctx)
        val engine = LocalInferenceEngine(ctx, capabilityOverride = { DeviceAiCapability(8192, false, true, 4) })
        val provider = LocalConversationProvider(engine)
        val outDir = ctx.getExternalFilesDir(null)!!
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val totalRamMb = memInfo.totalMem / 1_048_576L

        for (id in wanted) {
            val profile = LocalModelProfile.entries.first { it.id == id }
            runBlocking {
                if (manager.installedFile(profile) == null) {
                    Log.w(TAG, "downloading ${profile.id} (${profile.approximateSize})")
                    manager.download(profile)
                }
                val file = manager.installedFile(profile) ?: error("download failed for ${profile.id}: ${manager.states.value[profile]}")
                Log.w(TAG, "loading ${profile.id} (${file.name}, ${file.length() / 1_000_000} MB)")
                engine.load(profile, file).getOrThrow()

                val system = IntentSchema.systemPrompt(LocalDate.of(2027, 3, 1), "English")
                val options = ChatOptions(systemInstruction = system, jsonSchema = IntentSchema.schema, maxOutputTokens = 1024)
                val latencies = mutableListOf<Long>()
                var peakNativeHeapMb = 0L
                var peakPssMb = 0L
                var timeouts = 0
                var crashes = 0

                val results = EvalCorpus.cases.mapIndexed { index, c ->
                    val history = c.before.map { (role, t) -> AiChatMessage(role, t) } + AiChatMessage(ChatRole.USER, c.phrase)
                    val recent = history.takeLast(AssistantEngine.MAX_CONTEXT_TURNS)
                    val started = System.nanoTime()
                    var timedOut = false
                    fun text(r: AiResult<com.daraza.app.ai.provider.ChatResponse>) = (r as? AiResult.Success)?.value?.text.orEmpty()
                    val replies = mutableListOf<String>()
                    try {
                        val first = withTimeout(TURN_TIMEOUT_MS) {
                            text(provider.sendMessage(recent, options))
                        }
                        replies += first
                        if (IntentParser.parse(first) is ParseOutcome.Malformed) {
                            val repair = recent + AiChatMessage(ChatRole.MODEL, first.take(1500)) +
                                AiChatMessage(ChatRole.USER, "That was not valid JSON for the required schema. Reply again with ONLY the JSON object.")
                            val second = withTimeout(TURN_TIMEOUT_MS) {
                                text(provider.sendMessage(repair, options))
                            }
                            replies += second
                        }
                    } catch (_: TimeoutCancellationException) {
                        timedOut = true
                        timeouts++
                        engine.cancel()
                        replies += ""
                    } catch (e: Exception) {
                        crashes++
                        Log.e(TAG, "Crash on phrase \"${c.phrase}\"", e)
                        replies += ""
                    }
                    val ms = (System.nanoTime() - started) / 1_000_000
                    latencies += ms

                    val nativeMb = Debug.getNativeHeapAllocatedSize() / 1_048_576L
                    if (nativeMb > peakNativeHeapMb) peakNativeHeapMb = nativeMb
                    val dbgInfo = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
                    val pssMb = dbgInfo.totalPss / 1024L
                    if (pssMb > peakPssMb) peakPssMb = pssMb

                    val firstOut = replies.firstOrNull().orEmpty()
                    Log.w(TAG, "[${profile.id}] ${index + 1}/${EvalCorpus.cases.size} ${ms}ms ${if (timedOut) "TIMEOUT " else ""}\"${c.phrase}\" -> ${firstOut.take(110).replace('\n', ' ')}")
                    buildJsonObject {
                        put("phrase", c.phrase)
                        put("latencyMs", ms)
                        put("timedOut", timedOut)
                        put("replies", buildJsonArray { replies.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
                    }
                }

                val sortedLatencies = latencies.sorted()
                val medianMs = if (sortedLatencies.isNotEmpty()) sortedLatencies[sortedLatencies.size / 2] else 0L
                val p95Index = ((sortedLatencies.size * 95 + 99) / 100 - 1).coerceIn(0, (sortedLatencies.size - 1).coerceAtLeast(0))
                val p95Ms = if (sortedLatencies.isNotEmpty()) sortedLatencies[p95Index] else 0L
                val meanMs = if (latencies.isNotEmpty()) latencies.sum() / latencies.size else 0L

                val json = buildJsonObject {
                    put("datasetVersion", EvalCorpus.VERSION)
                    put("model", profile.id)
                    put("quantizationFile", file.name)
                    put("artifactBytes", file.length())
                    put("deviceModel", Build.MODEL)
                    put("androidVersion", "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                    put("abi", Build.SUPPORTED_ABIS.joinToString(", "))
                    put("deviceRamMb", totalRamMb)
                    put("runtime", "llama.cpp via NativeLlama JNI | n_ctx=2048 | n_batch=256 | greedy(temp=0) | threads=4 | max_tokens=256")
                    put("medianLatencyMs", medianMs)
                    put("p95LatencyMs", p95Ms)
                    put("meanLatencyMs", meanMs)
                    put("peakNativeHeapMb", peakNativeHeapMb)
                    put("peakPssMb", peakPssMb)
                    put("timeouts", timeouts)
                    put("crashes", crashes)
                    put("recordedWith", "llama.cpp via Daraza LocalConversationProvider on ${Build.MODEL}")
                    put("results", buildJsonArray { results.forEach { add(it) } })
                }
                File(outDir, "eval-${profile.id}.json").writeText(json.toString())
                Log.w(TAG, "saved eval-${profile.id}.json (median=${medianMs}ms p95=${p95Ms}ms mean=${meanMs}ms peakPSS=${peakPssMb}MB)")
                engine.unload()
            }
        }
        engine.close()
    }

    private companion object {
        const val TAG = "LocalModelEval"
        const val TURN_TIMEOUT_MS = 60_000L
    }
}
