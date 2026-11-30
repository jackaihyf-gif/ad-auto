package com.wisight.adauto.dns

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.system.OsConstants
import androidx.lifecycle.MutableLiveData
import com.wisight.adauto.MainActivity
import com.wisight.adauto.R
import com.wisight.adauto.core.AdRules
import dnsengine.Dnsengine
import dnsengine.Session

class HongguoDnsService : VpnService() {
    private var tunnel: ParcelFileDescriptor? = null
    private var engine: Session? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            shutdown()
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(NOTIFICATION, notification())
        if (engine != null) return START_STICKY
        try {
            val rules = assets.open("hongguo-dns.txt").bufferedReader().use { it.readText() }
            val builder = Builder().setSession(getString(R.string.dns_title))
                .addAllowedApplication(AdRules.HONGUO_PACKAGE)
                .addAddress(Dnsengine.ClientAddress, 32)
                .addDnsServer(Dnsengine.DNSAddress)
                .addRoute(Dnsengine.DNSAddress, 32)
                .allowFamily(OsConstants.AF_INET6)
                .setMtu(1500)
            if (Build.VERSION.SDK_INT >= 29) builder.setMetered(false)
            val descriptor = builder.establish() ?: throw SecurityException()
            tunnel = descriptor
            engine = Dnsengine.start(descriptor.fd.toLong(), rules, NetworkResolver(this))
            active = engine
            status.value = Status.RUNNING
        } catch (e: Exception) {
            shutdown(when (e) {
                is PackageManager.NameNotFoundException -> Status.MISSING_APP
                is SecurityException -> Status.NEEDS_CONSENT
                else -> Status.FAILED
            })
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onRevoke() {
        Handler(Looper.getMainLooper()).post {
            shutdown()
            stopSelf()
        }
    }

    override fun onDestroy() {
        if (engine != null || tunnel != null) shutdown()
        super.onDestroy()
    }

    private fun shutdown(next: Status = Status.OFF) {
        active = null
        try { engine?.close() } finally {
            engine = null
            tunnel?.close()
            tunnel = null
            status.value = next
            stopForeground(STOP_FOREGROUND_REMOVE)
        }
    }

    private fun notification(): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.dns_title), NotificationManager.IMPORTANCE_LOW))
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), flags)
        val stop = PendingIntent.getService(this, 1, Intent(this, HongguoDnsService::class.java).setAction(STOP), flags)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_bolt)
            .setContentTitle(getString(R.string.dns_running))
            .setContentText(getString(R.string.dns_scope))
            .setContentIntent(open).setOngoing(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.dns_stop), stop).build())
            .build()
    }

    enum class Status { OFF, RUNNING, MISSING_APP, NEEDS_CONSENT, FAILED }
    companion object {
        private const val CHANNEL = "hongguo_dns"
        private const val NOTIFICATION = 8662
        const val STOP = "com.wisight.adauto.dns.STOP"
        val status = MutableLiveData(Status.OFF)
        private var active: Session? = null
        val blocked: Long get() = active?.blocked() ?: 0L
        val queries: Long get() = active?.queries() ?: 0L
    }
}
