package com.prsocial.worker

import android.annotation.SuppressLint
import android.app.PictureInPictureParams
import android.content.ClipData
import android.content.ClipboardManager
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
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private val executor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("pr_worker_prefs", MODE_PRIVATE) }
    private val apiStore by lazy { SavedApiStore(prefs) }

    private val logHistory = StringBuilder()
    private var logDialog: AlertDialog? = null
    private var logDialogText: EditText? = null

    private lateinit var controlsPanel: LinearLayout
    private lateinit var logScroll: ScrollView
    private lateinit var apiLabelBox: EditText
    private lateinit var apiUrlBox: EditText
    private lateinit var apiKeyBox: EditText
    private lateinit var savedApiSpinner: Spinner
    private lateinit var igUsernameBox: EditText
    private lateinit var igAccountSpinner: Spinner
    private lateinit var actionSpinner: Spinner
    private lateinit var logView: TextView
    private lateinit var webView: WebView

    private var savedApis: List<SavedApiProfile> = emptyList()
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

        controlsPanel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        apiLabelBox = EditText(this).apply {
            hint = "API Label (e.g. PR Social Main)"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
        }
        apiUrlBox = EditText(this).apply {
            hint = "API Base URL (e.g. https://api.pr.social/api/v1)"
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

        controlsPanel.addView(apiLabelBox)
        controlsPanel.addView(apiUrlBox)
        controlsPanel.addView(apiKeyBox)

        savedApiSpinner = Spinner(this).apply {
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(
                    parent: AdapterView<*>?,
                    view: View?,
                    position: Int,
                    id: Long
                ) {
                    val item = savedApis.getOrNull(position) ?: return
                    apiStore.setSelectedIndex(position)
                    applySavedApi(item)
                }

                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            }
        }
        controlsPanel.addView(savedApiSpinner)

        val apiRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val saveVerifyBtn = Button(this).apply {
            text = "Save & Verify"
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f)
            setOnClickListener {
                saveCurrentApi()
                saveAndVerifyApi()
            }
        }
        val deleteApiBtn = Button(this).apply {
            text = "Del API"
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.8f)
            setOnClickListener { deleteSelectedApi() }
        }
        apiRow.addView(saveVerifyBtn)
        apiRow.addView(deleteApiBtn)
        controlsPanel.addView(apiRow)

        val igRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        igUsernameBox = EditText(this).apply {
            hint = "IG Username"
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
        }
        val addIgBtn = Button(this).apply { text = "Add IG"; setOnClickListener { addIgUsername() } }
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

        val btnRow1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val startBtn = Button(this).apply { text = "START"; setOnClickListener { startWorker() } }
        val stopBtn = Button(this).apply { text = "STOP"; setOnClickListener { stopWorker() } }
        val pipBtn = Button(this).apply { text = "PIP"; setOnClickListener { enterPipMode() } }
        val logsBtn = Button(this).apply { text = "LOGS"; setOnClickListener { showLogsDialog() } }
        val igLoginBtn = Button(this).apply {
            text = "IG LOGIN"
            setOnClickListener {
                log("IG: Opening instagram.com for login...")
                webView.loadUrl("https://www.instagram.com/")
            }
        }
        btnRow1.addView(startBtn)
        btnRow1.addView(stopBtn)
        btnRow1.addView(pipBtn)
        btnRow1.addView(logsBtn)
        btnRow1.addView(igLoginBtn)
        controlsPanel.addView(btnRow1)

        logView = TextView(this).apply {
            setBackgroundColor(Color.parseColor("#05080D"))
            setTextColor(Color.parseColor("#4ADE80"))
            textSize = 11f
            setPadding(10, 10, 10, 10)
        }
        logScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 170)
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
                    if (url != null) {
                        log("WEB: Loaded $url")
                        val order = activeOrder
                        if (order != null && url.contains("instagram.com", ignoreCase = true)) {
                            injectScript(order)
                        }
                    }
                }
            }
        }
        root.addView(webView)

        setContentView(root)
        reloadSavedApis(selectSaved = true)
        updatePipParams()
        log("INIT: PiP-enabled worker ready. Tap 'IG LOGIN' to sign in to Instagram.")
    }

    private fun showLogsDialog() {
        val content = EditText(this).apply {
            setText(if (logHistory.isNotEmpty()) logHistory.toString() else "No logs yet.")
            isFocusable = false
            isClickable = true
            setTextIsSelectable(true)
            textSize = 11f
            setBackgroundColor(Color.parseColor("#05080D"))
            setTextColor(Color.parseColor("#4ADE80"))
            setPadding(20, 20, 20, 20)
        }
        logDialogText = content

        val scroll = ScrollView(this).apply {
            addView(content)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        logDialog?.dismiss()
        logDialog = AlertDialog.Builder(this)
            .setTitle("Worker Logs")
            .setView(scroll)
            .setPositiveButton("Copy") { _, _ ->
                val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("PR Worker Logs", logHistory.toString()))
                Toast.makeText(this, "Logs copied", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("Clear") { _, _ ->
                logHistory.clear()
                logView.text = ""
                logDialogText?.setText("Logs cleared.")
            }
            .setNegativeButton("Close", null)
            .setOnDismissListener { logDialogText = null }
            .show()
    }

    private fun reloadSavedApis(selectSaved: Boolean) {
        savedApis = apiStore.loadAll()
        val labels = savedApis.map { "${it.label} (${it.apiUrl.removePrefix("https://")})" }
        savedApiSpinner.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            labels
        )
        val idx = apiStore.getSelectedIndex(savedApis.size)
        if (idx >= 0) {
            savedApiSpinner.setSelection(idx, false)
            if (selectSaved) applySavedApi(savedApis[idx])
        }
    }

    private fun applySavedApi(profile: SavedApiProfile) {
        apiLabelBox.setText(profile.label)
        apiUrlBox.setText(profile.apiUrl)
        apiKeyBox.setText(profile.apiKey)
        prefs.edit()
            .putString("api_url", profile.apiUrl)
            .putString("api_key", profile.apiKey)
            .apply()
    }

    private fun saveCurrentApi() {
        val url = apiUrlBox.text.toString().trim()
        val key = apiKeyBox.text.toString().trim()
        if (url.isBlank() || key.isBlank()) {
            log("ERR: API URL & Key required to save")
            return
        }
        val rawLabel = apiLabelBox.text.toString().trim()
        val label = if (rawLabel.isNotBlank()) rawLabel else url.removePrefix("https://").substringBefore("/")
        val updated = apiStore.upsert(SavedApiProfile(label, url, key))
        val newIdx = updated.indexOfFirst { it.apiUrl == url && it.label == label }.coerceAtLeast(0)
        apiStore.setSelectedIndex(newIdx)
        prefs.edit().putString("api_url", url).putString("api_key", key).apply()
        reloadSavedApis(selectSaved = false)
        savedApiSpinner.setSelection(newIdx)
        log("API SAVED: $label")
    }

    private fun deleteSelectedApi() {
        val idx = savedApiSpinner.selectedItemPosition
        if (idx !in savedApis.indices) return
        val removed = savedApis[idx]
        apiStore.deleteAt(idx)
        reloadSavedApis(selectSaved = true)
        log("API DELETED: ${removed.label}")
    }

    private fun updatePipParams() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            setPictureInPictureParams(
                PictureInPictureParams.Builder().setAspectRatio(Rational(9, 16)).build()
            )
        }
    }

    private fun enterPipMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            enterPictureInPictureMode(
                PictureInPictureParams.Builder().setAspectRatio(Rational(9, 16)).build()
            )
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
            log("ERR: ig_action_worker.js missing in assets/")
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
        log("JS: Injected worker for order [${order.id}]")
    }

    private fun postCompletion(payload: OrderCompletionPayload) {
        val cfg = readConfig()
        executor.execute {
            val res = WorkerApiClient(cfg).completeOrder(payload)
            handler.post {
                res.onSuccess { log("SYNCED [${payload.orderId}]") }
                    .onFailure { err -> log("SYNC FAIL: ${err.message}") }
                activeOrder = null
                isBusy = false
                CookieManager.getInstance().flush()
            }
        }
    }

    private fun log(msg: String) {
        val line = "[${System.currentTimeMillis() % 100000}] $msg\n"
        logHistory.append(line)
        if (logHistory.length > 60000) {
            logHistory.delete(0, logHistory.length - 40000)
        }
        logView.append(line)
        logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
        logDialogText?.setText(logHistory.toString())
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
