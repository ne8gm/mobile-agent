package com.ne8gm.mobileagent

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Minimal, dependency-free client for Gemini and any OpenAI-compatible chat API. Blocking: call from Dispatchers.IO. */
class LlmClient(private val prefs: Prefs) {

    fun complete(system: String, user: String, imageJpegBase64: String?): String {
        if (prefs.apiKey.isBlank()) throw IOException("API key is missing")
        return if (prefs.provider == Prefs.PROVIDER_OPENAI) openAi(system, user, imageJpegBase64)
        else gemini(system, user, imageJpegBase64)
    }

    private fun gemini(system: String, user: String, image: String?): String {
        val parts = JSONArray().put(JSONObject().put("text", user))
        if (image != null) {
            parts.put(
                JSONObject().put(
                    "inline_data",
                    JSONObject().put("mime_type", "image/jpeg").put("data", image)
                )
            )
        }
        val body = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
            .put(
                "generationConfig",
                JSONObject().put("temperature", 0.2).put("responseMimeType", "application/json")
            )
        val model = prefs.model.removePrefix("models/")
        val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent"
        val resp = JSONObject(post(url, mapOf("x-goog-api-key" to prefs.apiKey), body.toString()))
        val candidates = resp.optJSONArray("candidates")
        if (candidates == null || candidates.length() == 0) {
            throw IOException("Empty response: " + resp.toString().take(300))
        }
        val outParts = candidates.getJSONObject(0).optJSONObject("content")?.optJSONArray("parts")
            ?: throw IOException("No content: " + candidates.getJSONObject(0).toString().take(300))
        val sb = StringBuilder()
        for (i in 0 until outParts.length()) {
            val p = outParts.getJSONObject(i)
            if (p.optBoolean("thought", false)) continue
            sb.append(p.optString("text", ""))
        }
        return sb.toString()
    }

    private fun openAi(system: String, user: String, image: String?): String {
        val content = JSONArray().put(JSONObject().put("type", "text").put("text", user))
        if (image != null) {
            content.put(
                JSONObject().put("type", "image_url")
                    .put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$image"))
            )
        }
        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", system))
            .put(JSONObject().put("role", "user").put("content", content))
        val body = JSONObject()
            .put("model", prefs.model)
            .put("messages", messages)
            .put("temperature", 0.2)
        val url = prefs.baseUrl.trimEnd('/') + "/chat/completions"
        val resp = JSONObject(post(url, mapOf("Authorization" to "Bearer ${prefs.apiKey}"), body.toString()))
        val choices = resp.optJSONArray("choices")
        if (choices == null || choices.length() == 0) {
            throw IOException("Empty response: " + resp.toString().take(300))
        }
        return choices.getJSONObject(0).getJSONObject("message").optString("content", "")
    }

    private fun post(url: String, headers: Map<String, String>, body: String): String {
        var lastError: IOException? = null
        for (attempt in 0 until 3) {
            val conn = URL(url).openConnection() as HttpURLConnection
            try {
                conn.requestMethod = "POST"
                conn.connectTimeout = 30_000
                conn.readTimeout = 120_000
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
                if (code in 200..299) return text
                lastError = IOException("HTTP $code: ${text.take(400)}")
                if (code != 429 && code < 500) throw lastError
            } finally {
                conn.disconnect()
            }
            Thread.sleep(2000L * (attempt + 1))
        }
        throw lastError ?: IOException("Request failed")
    }
}
