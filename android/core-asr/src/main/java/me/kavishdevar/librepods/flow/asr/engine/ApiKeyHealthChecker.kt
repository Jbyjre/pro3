package me.kavishdevar.librepods.flow.asr.engine

import me.kavishdevar.librepods.flow.asr.model.ApiVendor
import me.kavishdevar.librepods.flow.asr.vault.ApiKeyEntry
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Result of a free, lightweight authenticated metadata check against a saved API key.
 */
data class KeyHealthResult(
    val keyId: String,
    val ok: Boolean,
    val httpStatus: Int,
    val latencyMs: Long,
    val summary: String,
)

/**
 * Verifies connectivity and key validity for Google AI Studio, Cohere, OpenRouter, Groq,
 * and OpenAI-compatible endpoints without spending generation quota.
 */
object ApiKeyHealthChecker {
    fun check(entry: ApiKeyEntry, timeoutMs: Int = 6_000): KeyHealthResult {
        val baseUrl = entry.resolvedBaseUrl().trimEnd('/')
        val (url, headers) = when (entry.vendor) {
            ApiVendor.GOOGLE_AI_STUDIO -> "$baseUrl/v1beta/models?pageSize=1" to mapOf("x-goog-api-key" to entry.secret)
            ApiVendor.COHERE -> "$baseUrl/models?page_size=1" to mapOf("Authorization" to "Bearer ${entry.secret}")
            ApiVendor.OPENROUTER -> "$baseUrl/auth/key" to mapOf("Authorization" to "Bearer ${entry.secret}")
            ApiVendor.GROQ, ApiVendor.OPENAI_COMPATIBLE -> "$baseUrl/models" to mapOf("Authorization" to "Bearer ${entry.secret}")
        }
        val startedNs = System.nanoTime()
        return try {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                for ((k, v) in headers) setRequestProperty(k, v)
            }
            try {
                val code = conn.responseCode
                val elapsedMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(1L)
                // Drain briefly so connections return cleanly to pool.
                runCatching {
                    val s = if (code in 200..299) conn.inputStream else conn.errorStream
                    s?.bufferedReader(Charsets.UTF_8)?.use { it.readText().take(256) }
                }
                when (code) {
                    in 200..299 -> KeyHealthResult(entry.id, ok = true, httpStatus = code, latencyMs = elapsedMs, summary = "Connected · $elapsedMs ms")
                    401, 403 -> KeyHealthResult(entry.id, ok = false, httpStatus = code, latencyMs = elapsedMs, summary = "Key rejected ($code)")
                    429 -> KeyHealthResult(entry.id, ok = false, httpStatus = code, latencyMs = elapsedMs, summary = "Rate limited (429)")
                    else -> KeyHealthResult(entry.id, ok = false, httpStatus = code, latencyMs = elapsedMs, summary = "HTTP $code")
                }
            } finally {
                conn.disconnect()
            }
        } catch (t: IOException) {
            val elapsedMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(1L)
            KeyHealthResult(entry.id, ok = false, httpStatus = 0, latencyMs = elapsedMs, summary = "Offline / unreachable")
        } catch (t: Throwable) {
            val elapsedMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(1L)
            KeyHealthResult(entry.id, ok = false, httpStatus = 0, latencyMs = elapsedMs, summary = t.message ?: "Error")
        }
    }
}
