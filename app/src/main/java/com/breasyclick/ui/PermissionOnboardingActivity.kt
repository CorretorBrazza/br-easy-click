package com.breasyclick.ui

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.widget.Button
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.breasyclick.R
import com.breasyclick.service.AutomationAccessibilityService
import com.breasyclick.util.applySystemBarInsets

class PermissionOnboardingActivity : AppCompatActivity() {

    private lateinit var statusAccessibility: TextView
    private lateinit var statusOverlay: TextView
    private lateinit var statusNotifications: TextView
    private lateinit var statusBattery: TextView

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { refreshStatuses() }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_permission_onboarding)
        applySystemBarInsets(findViewById(R.id.onboardingRoot))

        statusAccessibility = findViewById(R.id.statusAccessibility)
        statusOverlay = findViewById(R.id.statusOverlay)
        statusNotifications = findViewById(R.id.statusNotifications)
        statusBattery = findViewById(R.id.statusBattery)

        findViewById<Button>(R.id.btnAccessibility).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        findViewById<Button>(R.id.btnOverlay).setOnClickListener {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        }
        findViewById<Button>(R.id.btnNotifications).setOnClickListener {
            requestNotificationsPermission()
        }
        findViewById<Button>(R.id.btnBattery).setOnClickListener {
            requestIgnoreBatteryOptimizations()
        }
        findViewById<Button>(R.id.btnContinue).setOnClickListener {
            finish()
        }

        val notifGroup = findViewById<View>(R.id.groupNotifications)
        notifGroup.visibility = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            View.VISIBLE
        } else {
            View.GONE
        }
    }

    override fun onResume() {
        super.onResume()
        refreshStatuses()
    }

    private fun refreshStatuses() {
        statusAccessibility.text = statusText(isAccessibilityEnabled())
        statusOverlay.text = statusText(Settings.canDrawOverlays(this))
        statusNotifications.text = statusText(isNotificationsGranted())
        statusBattery.text = statusText(isIgnoringBatteryOptimizations())
    }

    private fun statusText(granted: Boolean): String {
        return getString(if (granted) R.string.status_granted else R.string.status_pending)
    }

    private fun isAccessibilityEnabled(): Boolean {
        val am = getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        val enabled = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        return enabled.any { it.resolveInfo.serviceInfo.name == AutomationAccessibilityService::class.java.name }
    }

    private fun isNotificationsGranted(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestNotificationsPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            refreshStatuses()
            return
        }
        if (isNotificationsGranted()) {
            refreshStatuses()
            return
        }
        notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun isIgnoringBatteryOptimizations(): Boolean {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    private fun requestIgnoreBatteryOptimizations() {
        if (isIgnoringBatteryOptimizations()) {
            refreshStatuses()
            return
        }
        // Usa a tela de lista (menos intrusiva; evita permissão REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).
        runCatching {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }.onFailure {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }
}
