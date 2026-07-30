package com.akguide.app

import android.annotation.SuppressLint
import android.app.*
import android.content.Intent
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.util.Log
import android.view.*
import android.webkit.*
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.google.gson.Gson
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Foreground service that:
 * 1. Loads the hosted bridge.html in a hidden WebView (Puter.js AI bridge)
 * 2. Draws a transparent full-screen overlay with highlight circle + instruction
 * 3. Coordinates with GuideAccessibilityService to get screen context
 * 4. Sends requests to the AI bridge and renders the response
 */
class OverlayService : Service() {

    companion object {
        private const val TAG = "OverlayService"
        private const val NOTIFICATION_ID = 1001
        private const val CHANNEL_ID = "akguide_overlay_channel"
        private const val ACTION_STOP = "com.akguide.app.ACTION_STOP"
        private const val ACTION_NEXT = "com.akguide.app.ACTION_NEXT"

        @Volatile
        var instance: OverlayService? = null
            private set

        /** Current goal set by the user */
        @Volatile
        var currentGoal: String = ""
            private set

        /** Whether the guide is actively running */
        @Volatile
        var isRunning: Boolean = false
            private set
    }

    private val serviceScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val gson = Gson()
    private val bridgeMutex = Mutex()
    private val history = mutableListOf<String>()

    // WebView for Puter.js bridge
    private var bridgeWebView: WebView? = null
    private var bridgeReady = false

    // Overlay views
    private var windowManager: WindowManager? = null
    private var overlayView: OverlayHighlightView? = null
    private var instructionView: View? = null
    private var dismissView: View? = null

    // Current step
    @Volatile
    var currentStep: GuideStep? = null
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification())
        Log.d(TAG, "Overlay service created")
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopGuide()
                return START_NOT_STICKY
            }
            ACTION_NEXT -> {
                requestNextStep()
                return START_NOT_STICKY
            }
        }

        val goal = intent?.getStringExtra("goal") ?: ""
        if (goal.isNotBlank()) {
            currentGoal = goal
        }

        isRunning = true
        history.clear()
        setupBridge()
        showOverlay()
        requestNextStep()

        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        isRunning = false
        instance = null
        removeOverlay()
        destroyBridge()
        serviceScope.cancel()
        Log.d(TAG, "Overlay service destroyed")
    }

    // ────────────────────────────────────────────────────────────
    // Puter.js Bridge (hidden WebView)
    // ────────────────────────────────────────────────────────────

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupBridge() {
        destroyBridge()

        bridgeWebView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            visibility = View.GONE

            // Add JavaScript interface for receiving responses
            addJavascriptInterface(BridgeCallback(), "AndroidBridge")

            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    bridgeReady = true
                    Log.d(TAG, "Bridge page loaded: $url")

                    // Inject Puter auth token so the bridge can auto-authenticate
                    val token = ApiConfig.PUTER_AUTH_TOKEN
                    if (token.isNotBlank()) {
                        view?.evaluateJavascript(
                            "if(typeof puter !== 'undefined' && puter.auth && puter.auth.setToken) { puter.auth.setToken('$token'); }",
                            null
                        )
                        Log.d(TAG, "Puter auth token injected into bridge")
                    }
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?
                ) {
                    super.onReceivedError(view, request, error)
                    Log.e(TAG, "Bridge load error: ${error?.description}")
                }
            }
        }

        // Load the hosted bridge page
        val bridgeUrl = ApiConfig.BRIDGE_URL
        Log.d(TAG, "Loading bridge URL: $bridgeUrl")
        bridgeWebView?.loadUrl(bridgeUrl)
    }

    private fun destroyBridge() {
        bridgeWebView?.apply {
            stopLoading()
            destroy()
        }
        bridgeWebView = null
        bridgeReady = false
    }

    /**
     * JavaScript interface for the bridge WebView to call back into Kotlin.
     */
    inner class BridgeCallback {
        @JavascriptInterface
        fun onGuideStepResponse(json: String) {
            Log.d(TAG, "Bridge response received: $json")
            serviceScope.launch {
                handleBridgeResponse(json)
            }
        }

        @JavascriptInterface
        fun onBridgeError(error: String) {
            Log.e(TAG, "Bridge error: $error")
            serviceScope.launch {
                updateInstruction("Error: $error", 0, 0)
            }
        }
    }

    /**
     * Sends a request to the Puter.js bridge via the hidden WebView.
     */
    private fun requestNextStep() {
        serviceScope.launch {
            bridgeMutex.withLock {
                if (!bridgeReady) {
                    Log.w(TAG, "Bridge not ready yet, retrying in 1s")
                    delay(1000)
                    if (!bridgeReady) {
                        updateInstruction("Bridge not ready. Check internet connection.", 0, 0)
                        return@withLock
                    }
                }

                // Get current screen context from accessibility service
                val a11y = GuideAccessibilityService.instance
                val screenContext = a11y?.refreshScreenContext() ?: ""

                if (screenContext.isBlank()) {
                    Log.w(TAG, "No screen context available")
                    updateInstruction("No screen data. Ensure accessibility is enabled.", 0, 0)
                    return@withLock
                }

                val goal = currentGoal
                val historyJson = gson.toJson(history.takeLast(ApiConfig.MAX_HISTORY_STEPS))

                // Escape the strings for JavaScript
                val escapedGoal = goal.escapeForJs()
                val escapedContext = screenContext.escapeForJs()
                val escapedHistory = historyJson.escapeForJs()

                val js = "getStepFromAndroid(\"$escapedGoal\", \"$escapedContext\", \"$escapedHistory\")"

                Log.d(TAG, "Sending request to bridge")
                bridgeWebView?.post {
                    try {
                        bridgeWebView?.evaluateJavascript(js, null)
                    } catch (e: Exception) {
                        Log.e(TAG, "Error calling bridge JS", e)
                    }
                }
            }
        }
    }

    /**
     * Handles the JSON response from the bridge.
     */
    private fun handleBridgeResponse(json: String) {
        try {
            // Try to extract JSON from the response (might have extra text)
            val cleanedJson = extractJson(json)
            val step = gson.fromJson(cleanedJson, GuideStep::class.java)

            currentStep = step
            Log.d(TAG, "Guide step: ${step.instruction} at (${step.targetX}, ${step.targetY}), done=${step.done}")

            if (step.done) {
                updateInstruction("✓ Task complete!", 0, 0)
                updateNotification("Task complete!")
                // Auto-dismiss after a few seconds
                serviceScope.launch {
                    delay(3000)
                    stopGuide()
                }
            } else {
                updateInstruction(step.instruction, step.targetX, step.targetY)
                updateNotification(step.instruction)
                // Add to history
                history.add(step.instruction)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error parsing bridge response: $json", e)
            updateInstruction("Error parsing AI response", 0, 0)
        }
    }

    /**
     * Extracts JSON from a string that might contain extra text/markdown.
     */
    private fun extractJson(text: String): String {
        // Try direct parse first
        val trimmed = text.trim()
        if (trimmed.startsWith("{")) return trimmed

        // Try to find JSON in markdown code block
        val jsonBlockRegex = """```(?:json)?\s*(\{.*?})\s*```""".toRegex(RegexOption.DOT_MATCHES_ALL)
        jsonBlockRegex.find(trimmed)?.groupValues?.get(1)?.let { return it }

        // Try to find first { ... } pair
        val start = trimmed.indexOf('{')
        val end = trimmed.lastIndexOf('}')
        if (start >= 0 && end > start) {
            return trimmed.substring(start, end + 1)
        }

        return trimmed
    }

    // ────────────────────────────────────────────────────────────
    // Overlay Drawing
    // ────────────────────────────────────────────────────────────

    /**
     * Shows the transparent full-screen overlay.
     */
    private fun showOverlay() {
        removeOverlay()

        // Main overlay view (highlight + instruction)
        overlayView = OverlayHighlightView(this)
        val overlayParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        overlayParams.gravity = Gravity.TOP or Gravity.START
        windowManager?.addView(overlayView, overlayParams)

        // Instruction label (semi-transparent, not touchable)
        instructionView = createInstructionView()
        val instrParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        )
        instrParams.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        instrParams.y = 100
        windowManager?.addView(instructionView, instrParams)

        // Dismiss/Next button (touchable)
        dismissView = createDismissView()
        val dismissParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        )
        dismissParams.gravity = Gravity.BOTTOM or Gravity.END
        dismissParams.x = 32
        dismissParams.y = 32
        windowManager?.addView(dismissView, dismissParams)
    }

    private fun removeOverlay() {
        overlayView?.let { windowManager?.removeView(it) }
        instructionView?.let { windowManager?.removeView(it) }
        dismissView?.let { windowManager?.removeView(it) }
        overlayView = null
        instructionView = null
        dismissView = null
    }

    /**
     * Updates the overlay to show the current instruction and highlight.
     */
    private fun updateInstruction(instruction: String, x: Int, y: Int) {
        // Update the highlight view
        overlayView?.setTarget(x, y, currentStep?.targetBounds ?: listOf(0, 0, 0, 0))

        // Update the instruction text
        (instructionView as? TextView)?.let { tv ->
            tv.text = instruction
            // Re-position the instruction label near the target, but clamped
            val params = tv.layoutParams as? WindowManager.LayoutParams
            if (params != null && x > 0 && y > 0) {
                // Place instruction above the target
                params.gravity = Gravity.TOP or Gravity.START
                params.x = (x - tv.width / 2).coerceIn(0, resources.displayMetrics.widthPixels - tv.width)
                params.y = (y - 200).coerceIn(50, resources.displayMetrics.heightPixels - 200)
                windowManager?.updateViewLayout(tv, params)
            }
        }
    }

    private fun createInstructionView(): TextView {
        return TextView(this).apply {
            text = "Starting..."
            setTextColor(Color.WHITE)
            setTextSize(16f)
            setPadding(24, 16, 24, 16)
            background = GradientDrawable().apply {
                setColor(0xE0222222.toInt())
                cornerRadius = 16f
            }
            maxWidth = 800
        }
    }

    private fun createDismissView(): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(8, 4, 8, 4)

            // Dismiss button
            val dismissBtn = TextView(context).apply {
                text = "✕"
                setTextColor(Color.WHITE)
                setTextSize(18f)
                setPadding(16, 8, 16, 8)
                background = GradientDrawable().apply {
                    setColor(0xE0F44336.toInt())
                    cornerRadius = 24f
                }
                setOnClickListener {
                    stopGuide()
                }
            }

            // Next button
            val nextBtn = TextView(context).apply {
                text = "▶ Next"
                setTextColor(Color.WHITE)
                setTextSize(14f)
                setPadding(16, 8, 16, 8)
                background = GradientDrawable().apply {
                    setColor(0xE04CAF50.toInt())
                    cornerRadius = 24f
                }
                setOnClickListener {
                    requestNextStep()
                }
            }

            addView(dismissBtn)
            addView(nextBtn)
        }
    }

    // ────────────────────────────────────────────────────────────
    // Custom View for Drawing Highlights
    // ────────────────────────────────────────────────────────────

    /**
     * Custom view that draws a pulsing highlight circle and optional
     * arrow pointing at the target element.
     */
    class OverlayHighlightView(context: android.content.Context) : View(context) {
        private var targetX = 0
        private var targetY = 0
        private var targetBounds = listOf(0, 0, 0, 0)
        private var animPhase = 0f
        private val animRunnable = object : Runnable {
            override fun run() {
                animPhase += 0.05f
                if (animPhase > 1f) animPhase = 0f
                invalidate()
                postDelayed(this, 50)
            }
        }
        private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x804CAF50.toInt() // Semi-transparent green
            style = Paint.Style.STROKE
            strokeWidth = 4f
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x304CAF50.toInt()
            style = Paint.Style.FILL
        }
        private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF4CAF50.toInt()
            style = Paint.Style.FILL
        }
        private val boundsPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x604CAF50.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 3f
            pathEffect = DashPathEffect(floatArrayOf(10f, 10f), 0f)
        }

        fun setTarget(x: Int, y: Int, bounds: List<Int>) {
            targetX = x
            targetY = y
            targetBounds = bounds
            invalidate()
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            post(animRunnable)
        }

        override fun onDetachedFromWindow() {
            removeCallbacks(animRunnable)
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (targetX == 0 && targetY == 0) return

            // Pulsing ring
            val pulse = 0.8f + 0.4f * Math.sin(animPhase * Math.PI * 2).toFloat()
            val radius = 40f * pulse

            highlightPaint.strokeWidth = 3f + 2f * pulse
            canvas.drawCircle(targetX.toFloat(), targetY.toFloat(), radius, highlightPaint)
            canvas.drawCircle(targetX.toFloat(), targetY.toFloat(), radius * 0.6f, fillPaint)

            // Draw bounds rectangle if available
            if (targetBounds.size == 4 && targetBounds[2] > targetBounds[0]) {
                val rect = RectF(
                    targetBounds[0].toFloat(),
                    targetBounds[1].toFloat(),
                    targetBounds[2].toFloat(),
                    targetBounds[3].toFloat()
                )
                canvas.drawRoundRect(rect, 8f, 8f, boundsPaint)
            }

            // Draw a small downward arrow above the circle
            drawArrow(canvas, targetX.toFloat(), targetY.toFloat() - radius - 30)
        }

        private fun drawArrow(canvas: Canvas, x: Float, y: Float) {
            val path = Path()
            path.moveTo(x, y + 20)           // Tip
            path.lineTo(x - 12, y)            // Left
            path.lineTo(x + 12, y)            // Right
            path.close()
            canvas.drawPath(path, arrowPaint)
        }
    }

    // ────────────────────────────────────────────────────────────
    // Notification
    // ────────────────────────────────────────────────────────────

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.overlay_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.overlay_channel_description)
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val stopIntent = Intent(this, OverlayService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this, 0, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopPending)
            .build()
    }

    private fun updateNotification(text: String) {
        val notification = buildNotification().apply {
            (this as? NotificationCompat.Builder)?.setContentText(text)
        }
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, buildNotification())
    }

    // ────────────────────────────────────────────────────────────
    // Lifecycle
    // ────────────────────────────────────────────────────────────

    private fun stopGuide() {
        isRunning = false
        currentGoal = ""
        history.clear()
        removeOverlay()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    // ────────────────────────────────────────────────────────────
    // Extensions
    // ────────────────────────────────────────────────────────────

    private fun String.escapeForJs(): String {
        return this
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
            .replace("\r", "\\r")
            .replace("\t", "\\t")
    }
}
