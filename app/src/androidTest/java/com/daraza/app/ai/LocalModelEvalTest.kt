package com.daraza.app.ai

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
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * OPT-IN recorder, not part of the normal pass/fail run: it needs internet (model download) and minutes of CPU.
 * Run it with `-e class com.daraza.app.ai.LocalModelEvalTest -e models gemma-3-270m-it,qwen3-0.6b` through `adb shell am instrument`
 * (never through Gradle's connected task, which uninstalls the app and would delete the downloaded models).
 *
 * For every phrase in [EvalCorpus] it asks the REAL on-device model exactly what the assistant would ask (same prompt, same
 * conversation slice, same one-shot repair on invalid JSON) and saves the raw replies to `eval-<model>.json` in the app's
 * external files dir. The JVM test `AssistantPhraseEvalTest` replays those recordings through the whole pipeline.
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
        // The recorder measures model quality, not this device's RAM gate, so it declares an 8 GB device.
        val engine = LocalInferenceEngine(ctx, capabilityOverride = { DeviceAiCapability(8192, false, true, 4) })
        val provider = LocalConversationProvider(engine)
        val outDir = ctx.getExternalFilesDir(null)!!

        for (id in wanted) {
            val profile = LocalModelProfile.entries.first { it.id == id }
            runBlocking {
                if (manager.installedFile(profile) == null) {
                    Log.w(TAG, "downloading ${profile.id} (${profile.approximateSize})")
                    manager.download(profile)
                }
                val file = manager.installedFile(profile) ?: error("download failed for ${profile.id}: ${manager.states.value[profile]}")
                Log.w(TAG, "loading ${profile.id} (${file.length() / 1_000_000} MB)")
                engine.load(profile, file).getOrThrow()

                val system = IntentSchema.systemPrompt(LocalDate.of(2027, 3, 1), "English")
                val options = ChatOptions(systemInstruction = system, jsonSchema = IntentSchema.schema, maxOutputTokens = 1024)
                val results = EvalCorpus.cases.mapIndexed { index, c ->
                    val history = c.before.map { (role, t) -> AiChatMessage(role, t) } + AiChatMessage(ChatRole.USER, c.phrase)
                    val recent = history.takeLast(AssistantEngine.MAX_CONTEXT_TURNS)
                    val started = System.nanoTime()
                    fun text(r: AiResult<com.daraza.app.ai.provider.ChatResponse>) = (r as? AiResult.Success)?.value?.text.orEmpty()
                    val first = text(provider.sendMessage(recent, options))
                    val replies = mutableListOf(first)
                    if (IntentParser.parse(first) is ParseOutcome.Malformed) {
                        val repair = recent + AiChatMessage(ChatRole.MODEL, first.take(1500)) +
                            AiChatMessage(ChatRole.USER, "That was not valid JSON for the required schema. Reply again with ONLY the JSON object.")
                        replies += text(provider.sendMessage(repair, options))
                    }
                    val ms = (System.nanoTime() - started) / 1_000_000
                    Log.w(TAG, "[${profile.id}] ${index + 1}/${EvalCorpus.cases.size} ${ms}ms \"${c.phrase}\" -> ${first.take(120).replace('\n', ' ')}")
                    buildJsonObject {
                        put("phrase", c.phrase)
                        put("latencyMs", ms)
                        put("replies", buildJsonArray { replies.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
                    }
                }
                val json = buildJsonObject {
                    put("model", profile.id)
                    put("recordedWith", "llama.cpp via Daraza LocalConversationProvider on ${android.os.Build.MODEL}")
                    put("results", buildJsonArray { results.forEach { add(it) } })
                }
                File(outDir, "eval-${profile.id}.json").writeText(json.toString())
                Log.w(TAG, "saved eval-${profile.id}.json")
                engine.unload()
            }
        }
        engine.close()
    }

    private companion object { const val TAG = "LocalModelEval" }
}
