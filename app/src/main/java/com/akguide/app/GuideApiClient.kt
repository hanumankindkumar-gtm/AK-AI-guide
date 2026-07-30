package com.akguide.app

import android.util.Log
import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * AI Bridge client — provider-agnostic.
 *
 * This is the "pluggable" layer. Currently it supports two modes:
 *
 * 1. **WebView Bridge (Puter.js)**: The default mode. Communicates through
 *    the hidden WebView in OverlayService. No API key needed — Puter.js
 *    handles auth via the user's free Puter account.
 *
 * 2. **Direct HTTP**: Can be swapped in when you have a real API endpoint
 *    (e.g., Claude API, OpenAI, etc.). Just set the endpoint in ApiConfig
 *    and change the USE_DIRECT_HTTP flag.
 *
 * The response format is always a GuideStep, regardless of which provider
 * is used behind the bridge.
 */
class GuideApiClient {

    companion object {
        private const val TAG = "GuideApiClient"

        /** Set to true to use direct HTTP instead of the Puter.js bridge */
        const val USE_DIRECT_HTTP = false

        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val gson = Gson()
    }

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(ApiConfig.BRIDGE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(ApiConfig.BRIDGE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .writeTimeout(ApiConfig.BRIDGE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .build()
    }

    /**
     * Gets the next step from the AI guide.
     *
     * @param screenContext Serialized screen node tree JSON
     * @param userGoal The user's stated task
     * @param history List of previous step instructions
     * @return GuideStep with the next instruction and target coordinates
     */
    suspend fun getNextStep(
        screenContext: String,
        userGoal: String,
        history: List<String>
    ): GuideStep {
        return if (USE_DIRECT_HTTP) {
            getNextStepDirectHttp(screenContext, userGoal, history)
        } else {
            // WebView bridge mode is handled by OverlayService directly
            // This method is here for the provider-agnostic interface
            getNextStepDirectHttp(screenContext, userGoal, history)
        }
    }

    /**
     * Direct HTTP mode — sends a POST request to a configurable endpoint.
     * Use this when you have a real API endpoint (e.g., your own server
     * that proxies to Claude, or any other AI API).
     *
     * Replace the endpoint URL in ApiConfig and set USE_DIRECT_HTTP = true.
     */
    private suspend fun getNextStepDirectHttp(
        screenContext: String,
        userGoal: String,
        history: List<String>
    ): GuideStep = suspendCancellableCoroutine { continuation ->
        val request = BridgeRequest(
            goal = userGoal,
            screenContext = screenContext,
            history = history.takeLast(ApiConfig.MAX_HISTORY_STEPS)
        )

        val jsonBody = gson.toJson(request)
        Log.d(TAG, "Sending request: goal=${userGoal.take(50)}...")

        val body = jsonBody.toRequestBody(JSON_MEDIA_TYPE)
        val httpRequest = Request.Builder()
            .url(ApiConfig.BRIDGE_URL)
            .post(body)
            .addHeader("Content-Type", "application/json")
            .build()

        httpClient.newCall(httpRequest).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                Log.e(TAG, "Bridge request failed", e)
                if (continuation.isActive) {
                    continuation.resumeWithException(e)
                }
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val responseBody = response.body?.string() ?: ""
                    if (!response.isSuccessful) {
                        throw IOException("HTTP ${response.code}: $responseBody")
                    }

                    Log.d(TAG, "Bridge response: ${responseBody.take(200)}...")
                    val step = parseGuideStep(responseBody)
                    if (continuation.isActive) {
                        continuation.resume(step)
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Error parsing response", e)
                    if (continuation.isActive) {
                        continuation.resumeWithException(e)
                    }
                }
            }
        })

        continuation.invokeOnCancellation {
            // Cancel the HTTP request if the coroutine is cancelled
        }
    }

    /**
     * Parses the AI response into a GuideStep.
     * Handles potential markdown code fences and extra text.
     */
    fun parseGuideStep(responseBody: String): GuideStep {
        val cleaned = responseBody.trim()

        // Try direct JSON parse
        if (cleaned.startsWith("{")) {
            return try {
                gson.fromJson(cleaned, GuideStep::class.java)
            } catch (e: Exception) {
                Log.w(TAG, "Direct JSON parse failed, trying extraction", e)
                extractAndParse(cleaned)
            }
        }

        return extractAndParse(cleaned)
    }

    private fun extractAndParse(text: String): GuideStep {
        // Extract JSON from markdown code block
        val jsonBlockRegex = """```(?:json)?\s*(\{.*?})\s*```"""
            .toRegex(RegexOption.DOT_MATCHES_ALL)
        jsonBlockRegex.find(text)?.groupValues?.get(1)?.let {
            return gson.fromJson(it, GuideStep::class.java)
        }

        // Find first { ... } pair
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start >= 0 && end > start) {
            return gson.fromJson(text.substring(start, end + 1), GuideStep::class.java)
        }

        throw IllegalArgumentException("No JSON found in response: ${text.take(100)}")
    }

    /**
     * Request body for the bridge API.
     */
    data class BridgeRequest(
        val goal: String,
        @SerializedName("screen_context")
        val screenContext: String,
        val history: List<String>
    )
}
