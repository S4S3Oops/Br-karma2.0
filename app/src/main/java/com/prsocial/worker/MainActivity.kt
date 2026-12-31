package com.prsocial.worker

import android.annotation.SuppressLint
import android.app.PictureInPictureParams
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Rational
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private val executor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("pr_worker_prefs", MODE_PRIVATE) }

    private lateinit var controlsPanel: LinearLayout
    private lateinit var logScroll: ScrollView
    private lateinit var apiUrlBox: EditText
    private lateinit var apiKeyBox: EditText
    private lateinit var igUsernameBox: EditText
    private lateinit var igAccountSpinner: Spinner
    private lateinit var actionSpinner: Spinner
    private lateinit var logView: TextView
    private lateinit var webView: WebView

    private var isRunning = false
    private var isBusy = false
    private var activeOrder: WorkerOrder? = null
    private var timeoutRunnable: Runnable? = null

    private val pollLoop = object : Runnable {
        override fun run() {
            if (!isRunning) return
            if (!isBusy) pollAndRunOrder()
            handler.postDelayed(this, 4000L)
        }
    }

    inner class WorkerBridge {
        @JavascriptInterface
        fun onOrderCompleted(rawJson: String) {
            handler.post {
                timeoutRunnable?.let { handler.removeCallbacks(it) }
                val json = JSONObject(rawJson)
                val order = activeOrder
                val payload = OrderCompletionPayload(
                    orderId = json.optString("order_id", order?.id ?: ""),
                    igUsername = json.optString("ig_username", order?.igUsername ?: ""),
                    action = json.optString("action", order?.action?.apiValue ?: "follow"),
                    targetUrl = json.optString("target_url", order?.targetUrl ?: ""),
                    finalUrl = json.optString("final_url", webView.url ?: ""),
                    status = json.optString("status", "failed"),
                    reason = json.optString("reason", "unknown"),
                    completedAt = json.optLong("completed_at", System.currentTimeMillis())
                )
                log("RESULT [${payload.orderId}] ${payload.action}: ${payload.status} (${payload.reason})")
                postCompletion(payload)
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0B1018"))
            setPadding(12, 12, 12, 12)
        }

        controlsPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        apiUrlBox = EditText(this).apply {
            hint = "API Base URL (e.g. https://your-domain.com)"
            setText(prefs.getString("api_url", ""))
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
        }
        apiKeyBox = EditText(this).apply {
            hint = "API Key / Bearer Token"
            setText(prefs.getString("api_key", ""))
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
        }
        val saveAuthBtn = Button(this).apply {
            text = "Save & Verify API"
            setOnClickListener { saveAndVerifyApi() }
        }
        controlsPanel.addView(apiUrlBox)
        controlsPanel.addView(apiKeyBox)
        controlsPanel.addView(saveAuthBtn)

        val igRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        igUsernameBox = EditText(this).apply {
            hint = "IG Username"
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
        }
        val addIgBtn = Button(this).apply {
            text = "Add IG"
            setOnClickListener { addIgUsername() }
        }
        igRow.addView(igUsernameBox)
        igRow.addView(addIgBtn)
        controlsPanel.addView(igRow)

        igAccountSpinner = Spinner(this)
        controlsPanel.addView(igAccountSpinner)
        reloadIgSpinner()

        actionSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                OrderAction.entries.map { it.name }
            )
            setSelection(prefs.getInt("action_idx", 0).coerceIn(0, OrderAction.entries.lastIndex))
        }
        controlsPanel.addView(actionSpinner)

        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val startBtn = Button(this).apply { text = "Start"; setOnClickListener { startWorker() } }
        val stopBtn = Button(this).apply { text = "Stop"; setOnClickListener { stopWorker() } }
        val pipBtn = Button(this).apply { text = "PiP"; setOnClickListener { enterPipMode() } }
        btnRow.addView(startBtn)
        btnRow.addView(stopBtn)
        btnRow.addView(pipBtn)
        controlsPanel.addView(btnRow)

        logView = TextView(this).apply {
            setBackgroundColor(Color.parseColor("#05080D"))
            setTextColor(Color.parseColor("#4ADE80"))
            textSize = 11f
            setPadding(10, 10, 10, 10)
            text = "[INIT] PiP-enabled worker ready.\n"
        }
        logScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 180)
            addView(logView)
        }
        controlsPanel.addView(logScroll)
        root.addView(controlsPanel)

        webView = WebView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.userAgentString = settings.userAgentString.replace("; wv", "")
            addJavascriptInterface(WorkerBridge(), "AndroidBridge")
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    val order = activeOrder ?: return
                    if (url != null && url.contains("instagram.com", ignoreCase = true)) {
                        injectScript(order)
                    }
                }
            }
        }
        root.addView(webView)

        setContentView(root)
        updatePipParams()
    }

    private fun updatePipParams() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val params = PictureInPictureParams.Builder()
                .setAspectRatio(Rational(9, 16))
                .build()
            setPictureInPictureParams(params)
        }
    }

    private fun enterPipMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val params = PictureInPictureParams.Builder()
                .setAspectRatio(Rational(9, 16))
                .build()
            enterPictureInPictureMode(params)
        } else {
            Toast.makeText(this, "Android 8.0+ lagbe PiP er jonno", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (isRunning && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            enterPipMode()
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        controlsPanel.visibility = if (isInPictureInPictureMode) View.GONE else View.VISIBLE
        webView.onResume()
        webView.resumeTimers()
    }

    private fun readConfig(): WorkerConfig {
        val idx = actionSpinner.selectedItemPosition.coerceIn(0, OrderAction.entries.lastIndex)
        prefs.edit().putInt("action_idx", idx).apply()
        return WorkerConfig(
            apiUrl = apiUrlBox.text.toString().trim(),
            apiKey = apiKeyBox.text.toString().trim(),
            activeIgUsername = (igAccountSpinner.selectedItem as? String).orEmpty(),
            actionMode = OrderAction.entries[idx]
        )
    }

    private fun saveAndVerifyApi() {
        val cfg = readConfig()
        if (cfg.apiUrl.isBlank() || cfg.apiKey.isBlank()) {
            log("ERR: API URL & Key required")
            return
        }
        prefs.edit().putString("api_url", cfg.apiUrl).putString("api_key", cfg.apiKey).apply()
        log("AUTH: Checking ${cfg.apiUrl} ...")
        executor.execute {
            val res = WorkerApiClient(cfg).verifyApi()
            handler.post {
                res.onSuccess { log("AUTH OK: $it") }
                    .onFailure { log("AUTH FAIL: ${it.message}") }
            }
        }
    }

    private fun addIgUsername() {
        val u = igUsernameBox.text.toString().trim().removePrefix("@")
        if (u.isBlank()) return
        val arr = JSONArray(prefs.getString("ig_users", "[]"))
        arr.put(u)
        prefs.edit().putString("ig_users", arr.toString()).apply()
        igUsernameBox.setText("")
        reloadIgSpinner()
        log("IG ADDED: @$u")
    }

    private fun reloadIgSpinner() {
        val arr = JSONArray(prefs.getString("ig_users", "[]"))
        val list = mutableListOf<String>()
        for (i in 0 until arr.length()) list.add(arr.optString(i))
        igAccountSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, list)
    }

    private fun startWorker() {
        val cfg = readConfig()
        if (cfg.apiUrl.isBlank() || cfg.apiKey.isBlank()) {
            log("ERR: Enter API URL & Key first")
            return
        }
        isRunning = true
        updatePipParams()
        log("STARTED | mode=${cfg.actionMode.name} | ig=${cfg.activeIgUsername}")
        handler.removeCallbacks(pollLoop)
        handler.post(pollLoop)
    }

    private fun stopWorker() {
        isRunning = false
        handler.removeCallbacks(pollLoop)
        timeoutRunnable?.let { handler.removeCallbacks(it) }
        isBusy = false
        log("STOPPED")
    }

    private fun pollAndRunOrder() {
        val cfg = readConfig()
        executor.execute {
            val res = WorkerApiClient(cfg).fetchNextOrder()
            handler.post {
                res.onSuccess { order ->
                    if (order != null && !isBusy) runOrder(order)
                }.onFailure { err ->
                    log("POLL ERR: ${err.message}")
                }
            }
        }
    }

    private fun runOrder(order: WorkerOrder) {
        isBusy = true
        activeOrder = order
        log("ORDER [${order.id}] (${order.action.apiValue}) -> ${order.targetUrl}")
        webView.loadUrl(order.targetUrl)

        timeoutRunnable = Runnable {
            if (!isBusy) return@Runnable
            postCompletion(
                OrderCompletionPayload(
                    orderId = order.id,
                    igUsername = order.igUsername,
                    action = order.action.apiValue,
                    targetUrl = order.targetUrl,
                    finalUrl = webView.url ?: order.targetUrl,
                    status = "timeout",
                    reason = "order_timeout",
                    completedAt = System.currentTimeMillis()
                )
            )
        }
        handler.postDelayed(timeoutRunnable!!, 42000L)
    }

    private fun injectScript(order: WorkerOrder) {
        val code = try {
            assets.open("ig_action_worker.js").bufferedReader().use { it.readText() }
        } catch (_: Exception) {
            return
        }
        val cfgJson = JSONObject().apply {
            put("orderId", order.id)
            put("igUsername", order.igUsername)
            put("targetUrl", order.targetUrl)
            put("action", order.action.apiValue)
            put("upperMaxY", 620)
            put("waitMs", 24000)
            put("confirmMs", 10000)
        }.toString()

        webView.evaluateJavascript("window.__PR_ORDER_CFG__ = $cfgJson;", null)
        webView.evaluateJavascript(code, null)
    }

    private fun postCompletion(payload: OrderCompletionPayload) {
        val cfg = readConfig()
        executor.execute {
            val res = WorkerApiClient(cfg).completeOrder(payload)
            handler.post {
                res.onSuccess { log("SYNCED [${payload.orderId}]") }
                    .onFailure { log("SYNC FAIL: ${it.message}") }
                activeOrder = null
                isBusy = false
                CookieManager.getInstance().flush()
            }
        }
    }

    private fun log(msg: String) {
        logView.append("[${System.currentTimeMillis() % 100000}] $msg\n")
    }

    override fun onStop() {
        super.onStop()
        CookieManager.getInstance().flush()
    }

    override fun onDestroy() {
        stopWorker()
        executor.shutdown()
        super.onDestroy()
    }
}
