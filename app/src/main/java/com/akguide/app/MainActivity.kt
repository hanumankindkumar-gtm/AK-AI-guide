package com.akguide.app

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.view.View
import android.view.accessibility.AccessibilityManager
import androidx.appcompat.app.AppCompatActivity
import com.akguide.app.databinding.ActivityMainBinding
import kotlinx.coroutines.*

/**
 * Main activity for AK Guide.
 *
 * Simple UI: text input for the goal, Start/Stop buttons,
 * permission warnings, and current step display.
 */
class MainActivity : AppCompatActivity() {

    companion object {
        private const val TAG = "MainActivity"
        private const val REQUEST_OVERLAY_PERMISSION = 1001
        private const val REQUEST_NOTIFICATION_PERMISSION = 1002
    }

    private lateinit var binding: ActivityMainBinding
    private val activityScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var pendingGoal: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupClickListeners()
        updatePermissionWarnings()
    }

    override fun onResume() {
        super.onResume()
        updatePermissionWarnings()
        updateServiceState()
    }

    override fun onDestroy() {
        super.onDestroy()
        activityScope.cancel()
    }

    private fun setupClickListeners() {
        binding.btnStart.setOnClickListener {
            val goal = binding.etGoal.text?.toString()?.trim() ?: ""
            if (goal.isBlank()) {
                binding.etGoal.error = "Please enter a goal"
                return@setOnClickListener
            }

            if (!checkOverlayPermission()) {
                pendingGoal = goal
                requestOverlayPermission()
                return@setOnClickListener
            }

            if (!isAccessibilityServiceEnabled()) {
                pendingGoal = goal
                openAccessibilitySettings()
                return@setOnClickListener
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                requestPermissions(
                    arrayOf(android.Manifest.permission.POST_NOTIFICATIONS),
                    REQUEST_NOTIFICATION_PERMISSION
                )
            }

            startGuide(goal)
        }

        binding.btnStop.setOnClickListener {
            stopGuide()
        }

        // Tap on warning texts to open settings
        binding.tvOverlayWarning.setOnClickListener {
            requestOverlayPermission()
        }

        binding.tvA11yWarning.setOnClickListener {
            openAccessibilitySettings()
        }
    }

    // ────────────────────────────────────────────────────────────
    // Permission Checks
    // ────────────────────────────────────────────────────────────

    private fun checkOverlayPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Settings.canDrawOverlays(this)
        } else {
            true
        }
    }

    private fun requestOverlayPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivityForResult(intent, REQUEST_OVERLAY_PERMISSION)
        }
    }

    private fun isAccessibilityServiceEnabled(): Boolean {
        val am = getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        val enabledServices = am.getEnabledAccessibilityServiceList(
            AccessibilityServiceInfo.FEEDBACK_ALL_MASK
        )
        return enabledServices.any {
            it.resolveInfo.serviceInfo.packageName == packageName
        }
    }

    private fun openAccessibilitySettings() {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        startActivity(intent)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQUEST_OVERLAY_PERMISSION -> {
                if (checkOverlayPermission() && pendingGoal != null) {
                    if (isAccessibilityServiceEnabled()) {
                        startGuide(pendingGoal!!)
                    } else {
                        openAccessibilitySettings()
                    }
                    pendingGoal = null
                }
            }
        }
    }

    private fun updatePermissionWarnings() {
        binding.tvOverlayWarning.visibility =
            if (checkOverlayPermission()) View.GONE else View.VISIBLE

        binding.tvA11yWarning.visibility =
            if (isAccessibilityServiceEnabled()) View.GONE else View.VISIBLE
    }

    // ────────────────────────────────────────────────────────────
    // Service Control
    // ────────────────────────────────────────────────────────────

    private fun startGuide(goal: String) {
        Log.d(TAG, "Starting guide with goal: $goal")

        val intent = Intent(this, OverlayService::class.java).apply {
            putExtra("goal", goal)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }

        updateServiceState()
    }

    private fun stopGuide() {
        Log.d(TAG, "Stopping guide")
        val intent = Intent(this, OverlayService::class.java).apply {
            action = "com.akguide.app.ACTION_STOP"
        }
        startService(intent)
        updateServiceState()
    }

    private fun updateServiceState() {
        val running = OverlayService.isRunning

        binding.btnStart.isEnabled = !running
        binding.btnStart.alpha = if (running) 0.5f else 1.0f

        binding.btnStop.isEnabled = running
        binding.btnStop.alpha = if (running) 1.0f else 0.5f

        binding.tvStatus.text = if (running) {
            "● Running — ${OverlayService.currentGoal.take(40)}"
        } else {
            getString(R.string.status_idle)
        }

        // Show current step card if running
        binding.cardStep.visibility = if (running) View.VISIBLE else View.GONE

        // Poll for current step updates
        if (running) {
            activityScope.launch {
                while (isActive) {
                    val step = OverlayService.instance?.currentStep
                    if (step != null) {
                        binding.tvCurrentStep.text = step.instruction
                    }
                    delay(500)
                }
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        // Handle notification permission result
    }
}
