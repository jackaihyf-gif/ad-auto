package com.wisight.adauto

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.wisight.adauto.core.SettingsManager
import com.wisight.adauto.databinding.ActivityMainBinding
import com.wisight.adauto.dns.DnsControls
import com.wisight.adauto.service.FloatingBallService

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var dnsControls: DnsControls

    private var rendering = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SettingsManager.init(this)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        dnsControls = DnsControls(this, binding, savedInstanceState?.getBoolean("launchHongguo") ?: false)
        setupListeners()
        binding.etCustomKeywords.setText(SettingsManager.customKeywords)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("launchHongguo", dnsControls.launchPending)
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    private fun setupListeners() {
        binding.btnAccessibility.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        binding.btnOverlay.setOnClickListener {
            openOverlaySettings()
        }
        binding.btnNotification.setOnClickListener {
            if (Build.VERSION.SDK_INT >= 33 && !isNotificationEnabled() &&
                !getPreferences(MODE_PRIVATE).getBoolean("askedNotification", false)
            ) {
                getPreferences(MODE_PRIVATE).edit().putBoolean("askedNotification", true).apply()
                requestNotificationPermissionIfNeeded()
            } else openNotificationSettings()
        }
        binding.switchSkip.setOnCheckedChangeListener { _, checked ->
            if (rendering) return@setOnCheckedChangeListener
            SettingsManager.adSkipEnabled = checked
            updateOverallStatus()
            // 两个开关都关闭时才真正停掉服务（悬浮球“隐藏”时服务要继续留着，见下）
            // 但开着调试浮层时服务不能停（浮层挂在它上面）
            if (checked && isOverlayEnabled()) FloatingBallService.start(this)
            if (!checked && !SettingsManager.ballEnabled && !SettingsManager.debugOverlayEnabled) {
                FloatingBallService.stop(this)
            }
        }
        binding.switchBall.setOnCheckedChangeListener { _, checked ->
            if (rendering) return@setOnCheckedChangeListener
            SettingsManager.ballEnabled = checked
            // “关闭悬浮球”不是移除窗口，而是把球体变成完全透明（见 FloatingBallService.updateBallStyle）：
            // 窗口保留 → 前台服务不必停 → App 不会被 MIUI/HyperOS 在后台挂起（否则就不会跳广告了）。
            if (checked) startBall()
            else if (!SettingsManager.adSkipEnabled && !SettingsManager.debugOverlayEnabled) FloatingBallService.stop(this)
            else FloatingBallService.instance?.refreshBallStyle()
            setBallAlphaControlsEnabled(checked)
        }
        setupBallAlphaControls()
        // 调试浮层：即时生效（不归“保存规则”管）
        binding.switchDebugOverlay.setOnCheckedChangeListener { _, checked ->
            if (rendering) return@setOnCheckedChangeListener
            SettingsManager.debugOverlayEnabled = checked
            // 服务没跑的话先拉起来（浮层挂在悬浮球服务上）
            if (checked) FloatingBallService.start(this)
            FloatingBallService.instance?.refreshDebugOverlay()
            Toast.makeText(
                this,
                if (checked) R.string.toast_debug_overlay_on else R.string.toast_debug_overlay_off,
                Toast.LENGTH_SHORT,
            ).show()
        }
        binding.btnSaveRules.setOnClickListener {
            SettingsManager.customKeywords = binding.etCustomKeywords.text?.toString()?.trim().orEmpty()
            Toast.makeText(this, R.string.toast_rule_saved, Toast.LENGTH_SHORT).show()
        }
    }

    private fun startBall() {
        if (!isOverlayEnabled()) {
            Toast.makeText(this, R.string.toast_overlay_required, Toast.LENGTH_SHORT).show()
            openOverlaySettings()
            return
        }
        try {
            FloatingBallService.start(this)
            Toast.makeText(this, R.string.toast_ball_started, Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, e.message ?: "启动失败", Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * 悬浮球透明度：滑杆（10%~100%，步长 5）。
     * 拖动即时生效（直接改运行中服务的球体 alpha），并持久化到设置。
     */
    private fun setupBallAlphaControls() {
        binding.sliderBallAlpha.value = SettingsManager.ballAlpha.toFloat()
        updateBallAlphaLabel(SettingsManager.ballAlpha)
        // 程序性 setValue 也会回调，所以先 set 再挂监听
        binding.sliderBallAlpha.addOnChangeListener { _, value, _ ->
            applyBallAlpha(value.toInt())
        }
    }

    private fun applyBallAlpha(alpha: Int) {
        val clamped = alpha.coerceIn(SettingsManager.BALL_ALPHA_MIN, SettingsManager.BALL_ALPHA_MAX)
        SettingsManager.ballAlpha = clamped
        updateBallAlphaLabel(clamped)
        FloatingBallService.instance?.refreshBallStyle()
    }

    private fun updateBallAlphaLabel(alpha: Int) {
        binding.tvBallAlphaValue.text = getString(R.string.ball_alpha_value, alpha)
    }

    /** 悬浮球关闭时透明度无意义：把控件置灰，避免误解 */
    private fun setBallAlphaControlsEnabled(enabled: Boolean) {
        binding.sliderBallAlpha.isEnabled = enabled
        binding.layoutBallAlpha.alpha = if (enabled) 1f else 0.4f
    }

    private fun refreshStatus() {
        val a11y = isAccessibilityEnabled()
        val overlay = isOverlayEnabled()
        val notif = Build.VERSION.SDK_INT < 33 || isNotificationEnabled()

        setStatus(binding.tvAccessibilityStatus, a11y)
        setStatus(binding.tvOverlayStatus, overlay)
        if (Build.VERSION.SDK_INT >= 33) {
            binding.cardNotification.visibility = View.VISIBLE
            setStatus(binding.tvNotificationStatus, notif)
        } else {
            binding.cardNotification.visibility = View.GONE
        }

        rendering = true
        binding.switchSkip.isChecked = SettingsManager.adSkipEnabled
        binding.switchBall.isChecked = SettingsManager.ballEnabled
        binding.switchDebugOverlay.isChecked = SettingsManager.debugOverlayEnabled
        rendering = false
        setBallAlphaControlsEnabled(SettingsManager.ballEnabled)

        if (a11y && overlay && FloatingBallService.instance == null &&
            (SettingsManager.ballEnabled || SettingsManager.adSkipEnabled || SettingsManager.debugOverlayEnabled)
        ) FloatingBallService.start(this)
        updateOverallStatus()
        binding.btnAccessibility.setText(if (a11y) R.string.btn_manage else R.string.btn_open)
        binding.btnOverlay.setText(if (overlay) R.string.btn_manage else R.string.btn_grant)
        binding.btnNotification.setText(if (notif) R.string.btn_manage else R.string.btn_grant)
    }

    private fun updateOverallStatus() {
        binding.tvOverallStatus.setText(when {
            !isAccessibilityEnabled() -> R.string.state_permission
            !SettingsManager.adSkipEnabled -> R.string.state_paused
            else -> R.string.state_ready
        })
    }

    private fun setStatus(view: TextView, enabled: Boolean) {
        view.setText(if (enabled) R.string.status_enabled else R.string.status_disabled)
        view.setTextColor(
            ContextCompat.getColor(
                this,
                if (enabled) R.color.status_green else R.color.status_red,
            )
        )
    }

    private fun isAccessibilityEnabled(): Boolean {
        val am = getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        val enabledServices =
            am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        return enabledServices.any { it.resolveInfo.serviceInfo.packageName == packageName }
    }

    private fun isOverlayEnabled(): Boolean = Settings.canDrawOverlays(this)

    private fun isNotificationEnabled(): Boolean =
        NotificationManagerCompat.from(this).areNotificationsEnabled()

    private fun openOverlaySettings() {
        try {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName"),
            )
            startActivity(intent)
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
        }
    }

    private fun openNotificationSettings() {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        startActivity(intent)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 100)
        }
    }
}
