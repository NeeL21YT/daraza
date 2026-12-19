package com.daraza.app.ai.http

import com.daraza.app.ai.provider.AiError
import com.daraza.app.ai.provider.AiResult
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** A fully-read HTTP response. The body is bounded so a misbehaving server cannot exhaust memory on a 2 GB phone. */
class HttpReply(val code: Int, val body: String, val bytes: ByteArray?, private val headers: Map<String, String>) {
    fun header(name: String): String? = headers[name.lowercase()]
}

/** One shared client: connection pooling and sensible mobile timeouts. No logging interceptor exists, so keys and content never reach logs. */
object AiHttp {
    const val MAX_BODY_BYTES = 12L * 1024 * 1024

    fun newClient(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .callTimeout(75, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()
}

/** Executes a request as a cancellable suspend call: cancelling the coroutine cancels the network call. */
suspend fun OkHttpClient.await(request: Request, wantBytes: Boolean = false): AiResult<HttpReply> {
    val call = newCall(request)
    return try {
        suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resume(AiResult.Failure(if (e is SocketTimeoutException || e.message?.contains("timeout", true) == true) AiError.Timeout else AiError.Network))
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use { r ->
                        try {
                            val source = r.body?.source()
                            source?.request(AiHttp.MAX_BODY_BYTES + 1)
                            if (source != null && source.buffer.size > AiHttp.MAX_BODY_BYTES) {
                                if (cont.isActive) cont.resume(AiResult.Failure(AiError.InvalidResponse))
                                return
                            }
                            val raw = source?.readByteArray() ?: ByteArray(0)
                            val headers = r.headers.names().associate { it.lowercase() to (r.header(it) ?: "") }
                            val reply = HttpReply(r.code, if (wantBytes) "" else String(raw, Charsets.UTF_8), if (wantBytes) raw else null, headers)
                            if (cont.isActive) cont.resume(AiResult.Success(reply))
                        } catch (e: IOException) {
                            if (cont.isActive) cont.resume(AiResult.Failure(if (e is SocketTimeoutException) AiError.Timeout else AiError.Network))
                        }
                    }
                }
            })
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        AiResult.Failure(AiError.Network)
    }
}

/**
 * Retry policy for AI requests ONLY (reading or interpreting). It is deliberately unrelated to financial writes: a timed-out
 * AI request is retried here, but a financial action is never re-executed by anything in this file.
 */
class RetryPolicy(
    val maxAttempts: Int = 3,
    private val baseDelayMs: Long = 600,
    private val maxDelayMs: Long = 8_000,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {
    suspend fun <T> run(call: suspend (attempt: Int) -> AiResult<T>): AiResult<T> {
        var attempt = 1
        while (true) {
            val result = call(attempt)
            val error = (result as? AiResult.Failure)?.error ?: return result
            if (!error.retryable || attempt >= maxAttempts) return result
            val wait = when (error) {
                // A server-sent Retry-After is honoured but capped, so the user is never left waiting minutes.
                is AiError.RateLimited -> (error.retryAfterSeconds?.times(1000) ?: backoff(attempt)).coerceAtMost(maxDelayMs)
                else -> backoff(attempt)
            }
            sleep(wait)
            attempt++
        }
    }

    private fun backoff(attempt: Int): Long = (baseDelayMs shl (attempt - 1)).coerceAtMost(maxDelayMs)
}
