package com.beacon

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.beacon.ble.BlePermissions
import com.beacon.diagnostics.BeaconLog

/**
 * D-112: keeps Bluetooth discovery (scan, advertising, the GATT server, and with them
 * retries, relaying and incoming messages) running while Beacon's screen is closed.
 *
 * Beacon has no server to wake it the way a push message wakes an internet messenger,
 * so the phone itself has to keep listening. Android only lets an app do that reliably
 * as a foreground service, which comes with a notification that stays while it runs.
 *
 * Runs only while the You tab's "Receive with Beacon closed" switch is on (the default).
 * Started by BeaconApp every time Beacon comes on screen (so it comes back if Android
 * ever stopped it) and when the switch is turned on; stopped when it's turned off, never
 * by the screen closing. It holds discovery through DiscoveryKeeper alongside the screen,
 * so turning it off with Beacon open leaves discovery running until the screen closes.
 */
class BeaconService : Service() {

    // Whether this service is currently one of DiscoveryKeeper's holders.
    private var holdingDiscovery = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as BeaconApplication
        // Android restarting the service (START_STICKY) after the switch was turned off.
        if (!app.backgroundListeningSettings.enabled.value) {
            stopSelf()
            return START_NOT_STICKY
        }
        // Bluetooth permission withdrawn in Settings: discovery can't run, and Android 14
        // refuses a connected device service without it.
        if (!BlePermissions.allGranted(this)) {
            BeaconLog.w(TAG, "Bluetooth permission missing; not listening in the background")
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                buildNotification(),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0
            )
        } catch (e: Exception) {
            // Android 12 and later may refuse when it restarts this service with Beacon
            // in the background. It starts again the next time Beacon is opened.
            BeaconLog.w(TAG, "Android didn't allow listening in the background right now", e)
            stopSelf()
            return START_NOT_STICKY
        }
        if (!holdingDiscovery) {
            holdingDiscovery = true
            BeaconLog.d(TAG, "Listening for messages in the background")
            app.discoveryKeeper.hold(this)
        }
        // If Android ends the process to free memory, it starts this service again later.
        return START_STICKY
    }

    override fun onDestroy() {
        if (holdingDiscovery) {
            holdingDiscovery = false
            BeaconLog.d(TAG, "Stopped listening in the background")
            // Discovery stops only if the screen isn't holding it too.
            (application as BeaconApplication).discoveryKeeper.release(this)
        }
        super.onDestroy()
    }

    private fun buildNotification() = run {
        createChannel()
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java)
                .setAction(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_beacon)
            .setContentTitle(getString(R.string.background_notification_title))
            .setContentText(getString(R.string.background_notification_text))
            .setStyle(NotificationCompat.BigTextStyle().bigText(getString(R.string.background_notification_text)))
            .setOngoing(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openApp)
            .build()
    }

    // Its own quiet channel, apart from the messages channel, so people can hide this
    // one without losing message notifications.
    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.background_channel_name),
            NotificationManager.IMPORTANCE_MIN
        ).apply {
            description = getString(R.string.background_channel_description)
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
    }

    companion object {
        private const val TAG = "BeaconService"
        private const val CHANNEL_ID = "background"
        // Different from MessageNotifier's id, so the two never replace each other.
        private const val NOTIFICATION_ID = 2

        // Called with Beacon on screen: Android 12 and later allow starting a foreground
        // service from there, not from the background. Does nothing with the switch off
        // or without Bluetooth permission, so the service is never asked to start only to
        // stop again before it could show its notification.
        fun start(context: Context) {
            val app = context.applicationContext as BeaconApplication
            if (!app.backgroundListeningSettings.enabled.value || !BlePermissions.allGranted(context)) return
            try {
                ContextCompat.startForegroundService(context, Intent(context, BeaconService::class.java))
            } catch (e: Exception) {
                BeaconLog.w(TAG, "Couldn't start listening in the background", e)
            }
        }

        // The switch was turned off. Discovery goes on while the screen holds it.
        fun stop(context: Context) {
            context.stopService(Intent(context, BeaconService::class.java))
        }
    }
}
