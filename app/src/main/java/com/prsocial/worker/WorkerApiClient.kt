package com.prsocial.worker

import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

class WorkerApiClient(private val config: WorkerConfig) {

    private fun baseUrl(): String = config.apiUrl.trim().trimEnd('/')

    fun verifyApi(): Result<String> = runCatching {
        val body = JSONObject().apply {
            put("api_key", config.apiKey)
            put("ig_username", config.activeIgUsername)
            put("action", config.actionMode.apiValue)
        }
        val raw = request("POST", "/worker/auth", body.toString())
        val json = JSONObject(raw)
        json.optString("message", json.optString("status", "connected"))
    }

    fun fetchNextOrder(): Result<WorkerOrder?> = runCatching {
        val encAction = URLEncoder.encode(config.actionMode.apiValue, "UTF-8")
        val encUser = URLEncoder.encode(config.activeIgUsername, "UTF-8")
        val raw = request("GET", "/worker/orders/next?action=$encAction&ig_username=$encUser", null)
        val root = JSONObject(raw)
        val obj = root.optJSONObject("order") ?: return@runCatching null

        val id = obj.optString("id", "")
        val url = obj.optString("url", obj.optString("target_url", ""))
        if (id.isBlank() || url.isBlank()) return@runCatching null

        WorkerOrder(
            id = id,
            targetUrl = url,
            action = OrderAction.fromApi(obj.optString("action", config.actionMode.apiValue)),
            igUsername = obj.optString("ig_username", config.activeIgUsername)
        )
    }

    fun completeOrder(payload: OrderCompletionPayload): Result<String> = runCatching {
        val body = JSONObject().apply {
            put("order_id", payload.orderId)
            put("ig_username", payload.igUsername)
            put("action", payload.action)
            put("target_url", payload.targetUrl)
            put("final_url", payload.finalUrl)
            put("status", payload.status)
            put("reason", payload.reason)
            put("completed_at", payload.completedAt)
        }
        request("POST", "/worker/orders/complete", body.toString())
    }

    private fun request(method: String, path: String, jsonBody: String?): String {
        val conn = (URL(baseUrl() + path).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15000
            readTimeout = 20000
            doInput = true
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Authorization", "Bearer ${config.apiKey}")
            setRequestProperty("X-API-Key", config.apiKey)
            if (jsonBody != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                OutputStreamWriter(outputStream, Charsets.UTF_8).use {
                    it.write(jsonBody)
                    it.flush()
                }
            }
        }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
        conn.disconnect()
        if (code !in 200..299) error("HTTP $code: $text")
        return text
    }
}
