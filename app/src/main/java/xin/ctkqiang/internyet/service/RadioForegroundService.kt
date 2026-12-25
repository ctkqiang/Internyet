package xin.ctkqiang.internyet.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import xin.ctkqiang.internyet.MainActivity
import xin.ctkqiang.internyet.R
import xin.ctkqiang.internyet.audio.WalkieAudioEngine
import xin.ctkqiang.internyet.ptt.PttController
import xin.ctkqiang.internyet.ptt.PttState
import xin.ctkqiang.internyet.ptt.RadioUiSnapshot
import xin.ctkqiang.internyet.transport.TransportFactory
import xin.ctkqiang.internyet.transport.TransportMode

/**
 * Foreground Service that keeps local radio discovery and audio playback alive when the screen locks.
 * Displays a persistent minimal notification with active channel info and a one-tap "Disconnect & Wipe Keys" action.
 */
class RadioForegroundService : Service() {

    inner class LocalBinder : Binder() {
        val controller: PttController
            get() = pttController

        val wipeEvents: SharedFlow<Unit>
            get() = _wipeEvents.asSharedFlow()

        fun refreshForegroundType() {
            promoteToForeground(pttController.uiState.value)
        }
    }

    private val binder = LocalBinder()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _wipeEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    private lateinit var pttController: PttController
    private var notificationJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()

        pttController = PttController(
            transportProvider = { mode -> TransportFactory.create(applicationContext, mode) },
            audioPipeline = WalkieAudioEngine(),
            isNearbySupported = TransportFactory.isNearbySupported
        )

        acquireWakeLock()
        promoteToForeground(pttController.uiState.value)
        pttController.start()

        notificationJob = serviceScope.launch {
            pttController.uiState.collect { snapshot ->
                if (!snapshot.isWiped) {
                    val manager = getSystemService(NotificationManager::class.java)
                    manager?.notify(NOTIFICATION_ID, buildNotification(snapshot))
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_WIPE_AND_EXIT -> {
                performWipeAndExit()
                return START_NOT_STICKY
            }
            ACTION_REFRESH_FGS -> {
                promoteToForeground(pttController.uiState.value)
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Keep running in background while user explicitly stays on channel;
        // user can tap "Disconnect & Wipe Keys" from the persistent notification anytime.
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        notificationJob?.cancel()
        releaseWakeLock()
        serviceScope.launch(Dispatchers.IO) {
            pttController.wipeAndShutdown()
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    fun performWipeAndExit() {
        notificationJob?.cancel()
        serviceScope.launch {
            pttController.wipeAndShutdown()
            releaseWakeLock()
            _wipeEvents.tryEmit(Unit)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun promoteToForeground(snapshot: RadioUiSnapshot) {
        val notification = buildNotification(snapshot)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val hasMic = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED

            val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                if (hasMic) {
                    types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                }
                types
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            }

            try {
                startForeground(NOTIFICATION_ID, notification, fgsType)
            } catch (_: SecurityException) {
                // Fallback if OS denies connectedDevice before runtime permissions are granted
                if (hasMic && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    try {
                        startForeground(
                            NOTIFICATION_ID,
                            notification,
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                        )
                    } catch (_: SecurityException) {
                        startForeground(NOTIFICATION_ID, notification)
                    }
                } else {
                    startForeground(NOTIFICATION_ID, notification)
                }
            }
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(snapshot: RadioUiSnapshot): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val wipeIntent = Intent(this, RadioForegroundService::class.java).apply {
            action = ACTION_WIPE_AND_EXIT
        }
        val wipePendingIntent = PendingIntent.getService(
            this,
            1,
            wipeIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val modeLabel = when (snapshot.transportMode) {
            TransportMode.HOTSPOT_UDP -> getString(R.string.transport_hotspot_udp)
            TransportMode.NEARBY -> getString(R.string.transport_nearby)
        }
        val stateLabel = when (val st = snapshot.pttState) {
            PttState.Idle -> getString(R.string.status_idle)
            is PttState.RequestingTx -> getString(R.string.status_requesting)
            is PttState.Transmitting -> getString(R.string.status_tx_countdown_format, st.remainingSeconds)
            is PttState.Receiving -> getString(R.string.status_rx_from_format, st.speakerCallsign)
        }

        val title = getString(R.string.notif_title_format, snapshot.channelId, modeLabel)
        val body = getString(
            R.string.notif_body_format,
            snapshot.callsign,
            stateLabel,
            snapshot.peers.size
        )

        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_radio_notif)
            .setContentTitle(title)
            .setContentText(body)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openPendingIntent)
            .addAction(
                0,
                getString(R.string.notif_action_wipe),
                wipePendingIntent
            )
            .build()
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            NOTIFICATION_CHANNEL_ID,
            getString(R.string.notif_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notif_channel_desc)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "InterNyet::RadioLink").apply {
            setReferenceCounted(false)
            acquire(WAKE_LOCK_TIMEOUT_MS)
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        } catch (_: Exception) {
        }
        wakeLock = null
    }

    companion object {
        const val ACTION_WIPE_AND_EXIT = "xin.ctkqiang.internyet.action.WIPE_AND_EXIT"
        const val ACTION_REFRESH_FGS = "xin.ctkqiang.internyet.action.REFRESH_FGS"
        private const val NOTIFICATION_CHANNEL_ID = "internyet_radio_link"
        private const val NOTIFICATION_ID = 4780
        private const val WAKE_LOCK_TIMEOUT_MS = 4 * 60 * 60 * 1000L // 4 hours max safety cap

        fun start(context: Context) {
            val intent = Intent(context, RadioForegroundService::class.java)
            ContextCompat.startForegroundService(context, intent)
        }

        fun sendWipeAndExit(context: Context) {
            val intent = Intent(context, RadioForegroundService::class.java).apply {
                action = ACTION_WIPE_AND_EXIT
            }
            context.startService(intent)
        }
    }
}
