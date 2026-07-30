package com.akguide.app

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.google.gson.Gson
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * AccessibilityService that watches the user's screen and dumps
 * the current accessibility node tree into compact JSON.
 *
 * Only processes TYPE_WINDOW_STATE_CHANGED and TYPE_WINDOW_CONTENT_CHANGED
 * events. Debounces rapid events to avoid flooding the AI bridge.
 */
class GuideAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "GuideA11y"

        @Volatile
        var instance: GuideAccessibilityService? = null
            private set

        /** Latest serialized screen context, accessible by other components */
        @Volatile
        var latestScreenContext: String = ""
            private set
    }

    private val serviceScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val debounceMutex = Mutex()
    private var debounceJob: Job? = null
    private val gson = Gson()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        Log.d(TAG, "Accessibility service connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return

        val eventType = event.eventType
        if (eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        ) {
            return
        }

        // Debounce: wait a bit before processing, cancel previous pending work
        serviceScope.launch {
            debounceMutex.withLock {
                debounceJob?.cancel()
                debounceJob = launch {
                    delay(ApiConfig.EVENT_DEBOUNCE_MS)
                    captureScreenContext()
                }
            }
        }
    }

    override fun onInterrupt() {
        Log.d(TAG, "Accessibility service interrupted")
    }

    override fun onDestroy() {
        super.onDestroy()
        instance = null
        serviceScope.cancel()
        Log.d(TAG, "Accessibility service destroyed")
    }

    /**
     * Captures the current screen's accessibility node tree and serializes
     * it into compact JSON.
     */
    private fun captureScreenContext() {
        try {
            val rootNode = rootInActiveWindow ?: return
            val packageName = rootNode.packageName?.toString() ?: ""

            val nodes = mutableListOf<ScreenNode>()
            traverseNodeTree(rootNode, nodes, packageName)

            val context = ScreenContext(
                packageName = packageName,
                nodes = nodes
            )

            latestScreenContext = gson.toJson(context)
            Log.d(TAG, "Captured screen context: ${nodes.size} nodes from $packageName")
        } catch (e: Exception) {
            Log.e(TAG, "Error capturing screen context", e)
        }
    }

    /**
     * Recursively traverses the accessibility node tree and collects
     * visible clickable nodes with text, contentDescription, or bounds.
     */
    private fun traverseNodeTree(
        node: AccessibilityNodeInfo,
        nodes: MutableList<ScreenNode>,
        packageName: String
    ) {
        val text = node.text?.toString() ?: ""
        val contentDesc = node.contentDescription?.toString() ?: ""
        val className = node.className?.toString() ?: ""
        val isClickable = node.isClickable

        // Get bounds
        val boundsRect = Rect()
        node.getBoundsInScreen(boundsRect)
        val bounds = listOf(
            boundsRect.left,
            boundsRect.top,
            boundsRect.right,
            boundsRect.bottom
        )

        // Skip nodes with no useful information
        val hasContent = text.isNotBlank() || contentDesc.isNotBlank()
        val hasValidBounds = boundsRect.width() > 0 && boundsRect.height() > 0

        if ((hasContent || isClickable) && hasValidBounds) {
            nodes.add(
                ScreenNode(
                    text = text,
                    contentDescription = contentDesc,
                    className = className,
                    clickable = isClickable,
                    bounds = bounds,
                    packageName = packageName
                )
            )
        }

        // Traverse children
        for (i in 0 until node.childCount) {
            try {
                val child = node.getChild(i) ?: continue
                traverseNodeTree(child, nodes, packageName)
                child.recycle()
            } catch (e: Exception) {
                // Skip malformed children
            }
        }
    }

    /**
     * Manually trigger a screen capture (called by OverlayService/AI bridge).
     */
    fun refreshScreenContext(): String {
        captureScreenContext()
        return latestScreenContext
    }
}
