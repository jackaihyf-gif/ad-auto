package com.wisight.adauto.dns

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.wisight.adauto.R
import com.wisight.adauto.core.AdRules
import com.wisight.adauto.databinding.ActivityMainBinding

internal class DnsControls(
    private val activity: AppCompatActivity,
    private val binding: ActivityMainBinding,
    var launchPending: Boolean,
) : DefaultLifecycleObserver {
    private val handler = Handler(Looper.getMainLooper())
    private val serviceIntent get() = Intent(activity, HongguoDnsService::class.java)
    private val permission = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == Activity.RESULT_OK && VpnService.prepare(activity) == null) {
            start()
        } else {
            launchPending = false
            render()
            toast(R.string.dns_consent)
        }
    }
    private val tick = object : Runnable {
        override fun run() {
            render()
            handler.postDelayed(this, 1500)
        }
    }

    init {
        binding.btnDns.setOnClickListener {
            if (HongguoDnsService.status.value == HongguoDnsService.Status.RUNNING) {
                openHongguo()
            } else {
                try {
                    activity.packageManager.getApplicationInfo(AdRules.HONGUO_PACKAGE, 0)
                    val consent = VpnService.prepare(activity)
                    launchPending = true
                    if (consent == null) start() else permission.launch(consent)
                } catch (_: PackageManager.NameNotFoundException) {
                    toast(R.string.dns_missing)
                } catch (_: RuntimeException) {
                    launchPending = false
                    toast(R.string.dns_failed)
                }
            }
        }
        binding.btnStopDns.setOnClickListener {
            launchPending = false
            activity.startService(serviceIntent.setAction(HongguoDnsService.STOP))
        }
        HongguoDnsService.status.observe(activity) { status ->
            render()
            if (status == HongguoDnsService.Status.RUNNING && launchPending) {
                launchPending = false
                openHongguo()
            }
        }
        activity.lifecycle.addObserver(this)
    }

    private fun start() {
        launchPending = true
        try {
            ContextCompat.startForegroundService(activity, serviceIntent)
        } catch (_: RuntimeException) {
            launchPending = false
            toast(R.string.dns_failed)
        }
    }

    private fun openHongguo() {
        val intent = activity.packageManager.getLaunchIntentForPackage(AdRules.HONGUO_PACKAGE)
        if (intent != null) {
            try {
                activity.startActivity(intent)
                return
            } catch (_: android.content.ActivityNotFoundException) { }
        }
        toast(R.string.dns_open_manually)
    }

    private fun toast(message: Int) = Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()

    private fun render() {
        val status = HongguoDnsService.status.value
        val running = status == HongguoDnsService.Status.RUNNING
        binding.tvDnsStatus.text = when (status) {
            HongguoDnsService.Status.RUNNING -> activity.getString(R.string.dns_counts,
                HongguoDnsService.blocked, HongguoDnsService.queries)
            HongguoDnsService.Status.MISSING_APP -> activity.getString(R.string.dns_missing)
            HongguoDnsService.Status.NEEDS_CONSENT -> activity.getString(R.string.dns_consent)
            HongguoDnsService.Status.FAILED -> activity.getString(R.string.dns_failed)
            else -> activity.getString(R.string.dns_idle)
        }
        binding.btnDns.setText(if (running) R.string.dns_open else R.string.dns_start)
        binding.btnStopDns.visibility = if (running) View.VISIBLE else View.GONE
    }

    override fun onStart(owner: LifecycleOwner) { tick.run() }
    override fun onStop(owner: LifecycleOwner) { handler.removeCallbacks(tick) }
}
