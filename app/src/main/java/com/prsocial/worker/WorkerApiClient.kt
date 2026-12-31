package com.prsocial.webview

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
        }.toString()

        val candidates = listOf(
            "POST" to "/worker/auth",
            "GET" to "/worker/auth",
            "GET" to "/auth",
            "GET" to "/me",
            "GET" to "/status",
            "GET" to "/tasks/next",
            "GET" to "/worker/orders/next"
        )

        val errors = mutableListOf<String>()
        for ((method, path) in candidates) {
            try {
                val raw = request(method, path, if (method == "POST") body else null)
                return@runCatching "$method $path -> $raw"
            } catch (e: Exception) {
                val msg = e.message ?: "err"
                errors.add("$method $path: $msg")
                if (!msg.startsWith("HTTP 404")) {
                    // Auth/method mismatch hole route exist kore
                    return@runCatching "Route found ($method $path) but $msg"
                }
            }
        }
        error(errors.joinToString(" | "))
    }

    fun fetchNextOrder(): Result<WorkerOrder?> = runCatching {
        val encAction = URLEncoder.encode(config.actionMode.apiValue, "UTF-8")
        val encUser = URLEncoder.encode(config.activeIgUsername, "UTF-8")
        val paths = listOf(
            "/worker/orders/next?action=$encAction&ig_username=$encUser",
            "/tasks/next?action=$encAction&ig_username=$encUser"
        )
        var raw = ""
        var ok = false
        for (p in paths) {
            try {
                raw = request("GET", p, null)
                ok = true
                break
            } catch (_: Exception) {
            }
        }
        if (!ok) return@runCatching null

        val root = JSONObject(raw)
        val obj = root.optJSONObject("order") ?: root.optJSONObject("task") ?: return@runCatching null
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
        }.toString()

        try {
            request("POST", "/worker/orders/complete", body)
        } catch (_: Exception) {
            request("POST", "/tasks/complete", body)
        }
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
        val text = stream?.let { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).use { r -> r.readText() } }.orEmpty()
        conn.disconnect()
        if (code !in 200..299) error("HTTP $code: $text")
        return text
    }
}
