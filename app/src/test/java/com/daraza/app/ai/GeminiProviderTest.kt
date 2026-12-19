package com.daraza.app.ai

import com.daraza.app.ai.gemini.GeminiConversationProvider
import com.daraza.app.ai.http.RetryPolicy
import com.daraza.app.ai.provider.AiChatMessage
import com.daraza.app.ai.provider.AiError
import com.daraza.app.ai.provider.AiResult
import com.daraza.app.ai.provider.ApiKeySource
import com.daraza.app.ai.provider.ChatOptions
import com.daraza.app.ai.provider.ChatRole
import com.daraza.app.ai.provider.ConnectionResult
import com.daraza.app.ai.provider.ProviderStatus
import com.daraza.app.ai.provider.toStatus
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class GeminiProviderTest {
    private lateinit var server: MockWebServer
    private val key = "AIzaSyD-abcdefghijklmnopqrstuvwxyz012345"
    private var model = "gemini-3.8-flash"
    private var fallbacks: List<String> = emptyList()
    private var now = 1_000_000L
    private val sleeps = mutableListOf<Long>()

    @Before fun start() { server = MockWebServer().also { it.start() } }
    @After fun stop() { server.shutdown() }

    private fun provider(
        keySource: ApiKeySource = ApiKeySource { AiResult.Success(key) },
        client: OkHttpClient = OkHttpClient(),
        fallback: suspend () -> List<String> = { fallbacks },
    ) = GeminiConversationProvider(
        client, keySource, { model }, server.url("/v1beta").toString(),
        RetryPolicy(maxAttempts = 3, sleep = { sleeps += it }),
        fallbackModels = fallback,
        nowMs = { now },
    )

    private fun ok(text: String, finish: String = "STOP") = MockResponse().setBody(
        """{"candidates":[{"content":{"role":"model","parts":[{"text":${Json.encodeToString(kotlinx.serialization.serializer<String>(), text)}}]},"finishReason":"$finish"}]}""",
    )

    private fun error(code: Int, status: String, message: String, extra: String = "") =
        MockResponse().setResponseCode(code).setBody("""{"error":{"code":$code,"message":"$message","status":"$status"$extra}}""")

    private val hello = listOf(AiChatMessage(ChatRole.USER, "Hello"))

    @Test fun `chat completion returns the text and sends the key only in the header`() = runTest {
        server.enqueue(ok("Namaste!"))
        val r = provider().sendMessage(hello, ChatOptions(systemInstruction = "Be brief"))
        assertEquals("Namaste!", (r as AiResult.Success).value.text)
        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/v1beta/models/gemini-3.8-flash:generateContent", req.path)
        assertEquals(key, req.getHeader("x-goog-api-key"))
        assertFalse(req.requestUrl.toString().contains("AIza"))
        assertFalse(req.requestUrl.toString().contains("key="))
        val body = Json.parseToJsonElement(req.body.readUtf8()).jsonObject
        assertEquals("Be brief", body["systemInstruction"]!!.jsonObject["parts"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content)
        assertEquals("user", body["contents"]!!.jsonArray[0].jsonObject["role"]!!.jsonPrimitive.content)
    }

    @Test fun `the model id is read from settings on every request`() = runTest {
        server.enqueue(ok("a")); server.enqueue(ok("b"))
        provider().also { it.sendMessage(hello); model = "gemini-3.5-flash-lite"; it.sendMessage(hello) }
        assertEquals("/v1beta/models/gemini-3.8-flash:generateContent", server.takeRequest().path)
        assertEquals("/v1beta/models/gemini-3.5-flash-lite:generateContent", server.takeRequest().path)
    }

    @Test fun `consecutive same-role turns are merged and roles map to user and model`() = runTest {
        server.enqueue(ok("x"))
        provider().sendMessage(listOf(
            AiChatMessage(ChatRole.USER, "one"), AiChatMessage(ChatRole.USER, "two"),
            AiChatMessage(ChatRole.MODEL, "reply"), AiChatMessage(ChatRole.USER, "three"),
        ))
        val contents = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject["contents"]!!.jsonArray
        assertEquals(listOf("user", "model", "user"), contents.map { it.jsonObject["role"]!!.jsonPrimitive.content })
        assertEquals("one\ntwo", contents[0].jsonObject["parts"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content)
    }

    @Test fun `structured output sends mime type and schema`() = runTest {
        server.enqueue(ok("""{"intent":"UNKNOWN_INTENT"}"""))
        val schema = buildJsonObject { put("type", "object") }
        provider().sendMessage(hello, ChatOptions(jsonSchema = schema))
        val cfg = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject["generationConfig"]!!.jsonObject
        assertEquals("application/json", cfg["responseMimeType"]!!.jsonPrimitive.content)
        assertEquals("object", cfg["responseJsonSchema"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("LOW", cfg["thinkingConfig"]!!.jsonObject["thinkingLevel"]!!.jsonPrimitive.content)
    }

    @Test fun `if Google rejects the optional schema fields the request is retried once in plain JSON mode`() = runTest {
        server.enqueue(error(400, "INVALID_ARGUMENT", "Unknown name responseJsonSchema"))
        server.enqueue(ok("""{"intent":"UNKNOWN_INTENT"}"""))
        val r = provider().sendMessage(hello, ChatOptions(jsonSchema = buildJsonObject { put("type", "object") }))
        assertTrue(r is AiResult.Success)
        server.takeRequest()
        val retry = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject["generationConfig"]!!.jsonObject
        assertNull(retry["responseJsonSchema"]); assertNull(retry["thinkingConfig"])
        assertEquals("application/json", retry["responseMimeType"]!!.jsonPrimitive.content)
        assertEquals(2, server.requestCount)
    }

    @Test fun `thought parts are never returned as the answer`() = runTest {
        server.enqueue(MockResponse().setBody("""{"candidates":[{"content":{"parts":[{"text":"thinking...","thought":true},{"text":"Answer"}]},"finishReason":"STOP"}]}"""))
        assertEquals("Answer", (provider().sendMessage(hello) as AiResult.Success).value.text)
    }

    // ------------------------------------------------------------------ connection test

    @Test fun `connection test succeeds only on a real 200 and marks CONNECTED`() = runTest {
        server.enqueue(ok("OK"))
        val r = provider().testConnection()
        assertEquals(ConnectionResult.Connected, r)
        assertEquals(ProviderStatus.CONNECTED, r.toStatus())
        assertEquals(1, server.requestCount)
    }

    @Test fun `a 200 with an empty answer from a thinking model still counts as connected`() = runTest {
        server.enqueue(MockResponse().setBody("""{"candidates":[{"finishReason":"MAX_TOKENS","content":{"role":"model"}}]}"""))
        assertEquals(ConnectionResult.Connected, provider().testConnection())
    }

    @Test fun `invalid key is reported for 400 401 and 403`() = runTest {
        for (r in listOf(
            error(400, "INVALID_ARGUMENT", "API key not valid. Please pass a valid API key."),
            error(401, "UNAUTHENTICATED", "The API key is missing, invalid, or expired."),
            error(403, "PERMISSION_DENIED", "Your API key was reported as leaked."),
        )) {
            server.enqueue(r)
            val result = provider().testConnection()
            assertEquals(ConnectionResult.Failed(AiError.InvalidApiKey), result)
            assertEquals(ProviderStatus.INVALID_KEY, result.toStatus())
        }
        assertEquals(3, server.requestCount) // never retried
    }

    @Test fun `no key configured fails before any network call`() = runTest {
        val r = provider(ApiKeySource { AiResult.Failure(AiError.NotConfigured) }).testConnection()
        assertEquals(ConnectionResult.Failed(AiError.NotConfigured), r)
        assertEquals(0, server.requestCount)
        assertEquals(AiResult.Failure(AiError.KeyUnrecoverable), provider(ApiKeySource { AiResult.Failure(AiError.KeyUnrecoverable) }).sendMessage(hello))
    }

    @Test fun `unavailable model maps to ModelUnavailable`() = runTest {
        server.enqueue(error(404, "NOT_FOUND", "models/gemini-9 is not found for API version v1beta"))
        assertEquals(AiResult.Failure(AiError.ModelUnavailable), provider().sendMessage(hello))
        assertEquals(1, server.requestCount)
    }

    // ------------------------------------------------------------------ rate limiting and server errors

    @Test fun `rate limit is retried with backoff and then succeeds`() = runTest {
        server.enqueue(error(429, "RESOURCE_EXHAUSTED", "Resource exhausted").addHeader("Retry-After", "2"))
        server.enqueue(ok("fine"))
        assertTrue(provider().sendMessage(hello) is AiResult.Success)
        assertEquals(listOf(2000L), sleeps)
    }

    @Test fun `persistent rate limit surfaces RateLimited with the advised delay`() = runTest {
        repeat(3) { server.enqueue(error(429, "RESOURCE_EXHAUSTED", "Quota", ""","details":[{"retryDelay":"33s"}]""")) }
        val r = provider().sendMessage(hello)
        assertEquals(AiResult.Failure(AiError.RateLimited(33)), r)
        assertEquals(3, server.requestCount)
    }

    @Test fun `a daily quota is not retried`() = runTest {
        server.enqueue(error(429, "RESOURCE_EXHAUSTED", "You exceeded your quota per day"))
        assertEquals(AiResult.Failure(AiError.QuotaExceeded), provider().sendMessage(hello))
        assertEquals(1, server.requestCount)
    }

    @Test fun `503 is retried then reported as a server error`() = runTest {
        repeat(3) { server.enqueue(error(503, "UNAVAILABLE", "The model is overloaded")) }
        assertEquals(AiResult.Failure(AiError.Server(503)), provider().sendMessage(hello))
        assertEquals(3, server.requestCount)
    }

    @Test fun `500 then success recovers`() = runTest {
        server.enqueue(error(500, "INTERNAL", "oops")); server.enqueue(ok("recovered"))
        assertEquals("recovered", (provider().sendMessage(hello) as AiResult.Success).value.text)
    }

    // ------------------------------------------------------------------ invalid responses

    @Test fun `malformed JSON body is an invalid response`() = runTest {
        repeat(3) { server.enqueue(MockResponse().setBody("<html>proxy error</html>")) }
        assertEquals(AiResult.Failure(AiError.InvalidResponse), provider().sendMessage(hello))
    }

    @Test fun `no candidates is invalid and a blocked prompt is reported as blocked`() = runTest {
        server.enqueue(MockResponse().setBody("""{"promptFeedback":{"blockReason":"SAFETY"}}"""))
        assertEquals(AiResult.Failure(AiError.ContentBlocked), provider().sendMessage(hello))
        repeat(3) { server.enqueue(MockResponse().setBody("""{"candidates":[]}""")) }
        assertEquals(AiResult.Failure(AiError.InvalidResponse), provider().sendMessage(hello))
    }

    @Test fun `a safety finish reason is blocked content`() = runTest {
        server.enqueue(MockResponse().setBody("""{"candidates":[{"finishReason":"SAFETY"}]}"""))
        assertEquals(AiResult.Failure(AiError.ContentBlocked), provider().sendMessage(hello))
    }

    @Test fun `truncated structured output is rejected instead of half-parsed`() = runTest {
        repeat(3) { server.enqueue(ok("""{"intent":"CRE""", finish = "MAX_TOKENS")) }
        assertEquals(AiResult.Failure(AiError.InvalidResponse), provider().sendMessage(hello, ChatOptions(json = true)))
    }

    @Test fun `empty user message is refused locally`() = runTest {
        assertTrue(provider().sendMessage(listOf(AiChatMessage(ChatRole.USER, "  "))) is AiResult.Failure)
        assertEquals(0, server.requestCount)
    }

    @Test fun `error details never echo the key`() = runTest {
        repeat(2) { server.enqueue(error(400, "INVALID_ARGUMENT", "Bad request near $key here")) } // full request, then the plain fallback
        val e = (provider().sendMessage(hello) as AiResult.Failure).error as AiError.UnsupportedRequest
        assertFalse(e.detail.contains("AIza"))
    }

    // ------------------------------------------------------------------ network failures and cancellation

    @Test fun `a stalled server is a timeout`() = runTest {
        repeat(3) { server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)) }
        val fast = OkHttpClient.Builder().readTimeout(150, TimeUnit.MILLISECONDS).build()
        assertEquals(ConnectionResult.Failed(AiError.Timeout), provider(client = fast).testConnection())
    }

    @Test fun `an unreachable server is a network error`() = runTest {
        val p = provider()
        server.shutdown()
        assertEquals(ConnectionResult.Failed(AiError.Network), p.testConnection())
    }

    @Test fun `cancelling the coroutine cancels the request`() = runTest {
        server.enqueue(ok("late").setBodyDelay(5, TimeUnit.SECONDS))
        val job = launch { provider().sendMessage(hello) }
        yield()
        Thread.sleep(200)
        job.cancel()
        job.join()
        assertTrue(job.isCancelled)
    }

    @Test fun `await propagates cancellation as CancellationException`() = runTest {
        server.enqueue(ok("late").setBodyDelay(5, TimeUnit.SECONDS))
        val deferred = async { provider().sendMessage(hello) }
        Thread.sleep(200)
        deferred.cancel()
        try { deferred.await(); org.junit.Assert.fail() } catch (_: CancellationException) {}
    }

    // ------------------------------------------------------------------ model fallback

    @Test fun `moves on to fallback models when the primary model fails or times out`() = runTest {
        fallbacks = listOf("gemini-3.6-flash", "gemini-3.5-flash-lite")
        val fast = OkHttpClient.Builder().readTimeout(150, TimeUnit.MILLISECONDS).build()
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        server.enqueue(error(503, "UNAVAILABLE", "Overloaded"))
        server.enqueue(ok("Answered by lite"))

        val r = provider(client = fast).sendMessage(hello)
        assertEquals("Answered by lite", (r as AiResult.Success).value.text)
        assertEquals(listOf(
            "/v1beta/models/gemini-3.8-flash:generateContent",
            "/v1beta/models/gemini-3.6-flash:generateContent",
            "/v1beta/models/gemini-3.5-flash-lite:generateContent",
        ), List(3) { server.takeRequest().path })
        assertTrue(sleeps.isEmpty()) // never slept retrying a dead/stalled model before moving on
    }

    @Test fun `invalid key stops immediately without trying fallback models`() = runTest {
        fallbacks = listOf("gemini-3.6-flash", "gemini-3.5-flash-lite")
        server.enqueue(error(401, "UNAUTHENTICATED", "Invalid API key"))
        assertEquals(AiResult.Failure(AiError.InvalidApiKey), provider().sendMessage(hello))
        assertEquals(1, server.requestCount)
    }

    @Test fun `content blocked stops immediately without trying fallback models`() = runTest {
        fallbacks = listOf("gemini-3.6-flash")
        server.enqueue(MockResponse().setBody("""{"candidates":[{"finishReason":"SAFETY"}]}"""))
        assertEquals(AiResult.Failure(AiError.ContentBlocked), provider().sendMessage(hello))
        assertEquals(1, server.requestCount)
    }

    @Test fun `failing model enters cooldown so the working fallback runs first until cooldown expires`() = runTest {
        fallbacks = listOf("gemini-3.6-flash", "gemini-3.5-flash-lite")
        val p = provider()
        server.enqueue(error(429, "RESOURCE_EXHAUSTED", "You exceeded your quota per day"))
        server.enqueue(ok("from 3.6"))
        assertEquals("from 3.6", (p.sendMessage(hello) as AiResult.Success).value.text)

        // Second request skips cooled-down 3.8 and goes straight to 3.6
        server.enqueue(ok("still from 3.6"))
        assertEquals("still from 3.6", (p.sendMessage(hello) as AiResult.Success).value.text)

        // After cooldown expires, 3.8 is tried first again
        now += 11 * 60_000L
        server.enqueue(ok("recovered 3.8"))
        assertEquals("recovered 3.8", (p.sendMessage(hello) as AiResult.Success).value.text)

        assertEquals(listOf(
            "/v1beta/models/gemini-3.8-flash:generateContent",
            "/v1beta/models/gemini-3.6-flash:generateContent",
            "/v1beta/models/gemini-3.6-flash:generateContent",
            "/v1beta/models/gemini-3.8-flash:generateContent",
        ), List(4) { server.takeRequest().path })
    }

    @Test fun `when all models fail returns the primary rate limit rather than a fallback 404`() = runTest {
        fallbacks = listOf("gemini-3.6-flash")
        server.enqueue(error(429, "RESOURCE_EXHAUSTED", "Rate limit", ""","details":[{"retryDelay":"12s"}]"""))
        server.enqueue(error(404, "NOT_FOUND", "Model not found"))
        assertEquals(AiResult.Failure(AiError.RateLimited(12)), provider().sendMessage(hello))
        assertEquals(2, server.requestCount)
    }

    @Test fun `connection test also falls back if primary model is unavailable`() = runTest {
        fallbacks = listOf("gemini-3.6-flash")
        server.enqueue(error(404, "NOT_FOUND", "Not found"))
        server.enqueue(ok("OK"))
        assertEquals(ConnectionResult.Connected, provider().testConnection())
        assertEquals(listOf(
            "/v1beta/models/gemini-3.8-flash:generateContent",
            "/v1beta/models/gemini-3.6-flash:generateContent",
        ), List(2) { server.takeRequest().path })
    }
}
