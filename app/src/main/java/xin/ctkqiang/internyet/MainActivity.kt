package xin.ctkqiang.internyet

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.media.AudioManager
import android.os.Bundle
import android.os.IBinder
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import xin.ctkqiang.internyet.ptt.PttController
import xin.ctkqiang.internyet.ptt.RadioUiSnapshot
import xin.ctkqiang.internyet.service.PermissionHelper
import xin.ctkqiang.internyet.service.RadioForegroundService
import xin.ctkqiang.internyet.transport.TransportFactory
import xin.ctkqiang.internyet.transport.TransportMode
import xin.ctkqiang.internyet.ui.AppLanguage
import xin.ctkqiang.internyet.ui.LocalizedContextWrapper
import xin.ctkqiang.internyet.ui.WalkieTalkieScreen
import xin.ctkqiang.internyet.ui.theme.InterNyetTheme

class MainActivity : ComponentActivity() {

    private var serviceBinder: RadioForegroundService.LocalBinder? = null
    private var controller: PttController? = null
    private var isBound = false
    private var stateCollectJob: Job? = null
    private var wipeCollectJob: Job? = null

    private val uiSnapshotFlow = MutableStateFlow(
        RadioUiSnapshot(isNearbySupported = TransportFactory.isNearbySupported)
    )
    private var missingPermissionsState by mutableStateOf<List<String>>(emptyList())
    private var hasMicPermissionState by mutableStateOf(false)
    private var appLanguage by mutableStateOf(AppLanguage.SYSTEM)

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        refreshPermissions()
        serviceBinder?.refreshForegroundType()
        controller?.retryTransport()
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as? RadioForegroundService.LocalBinder ?: return
            serviceBinder = binder
            controller = binder.controller
            isBound = true

            stateCollectJob?.cancel()
            stateCollectJob = lifecycleScope.launch {
                binder.controller.uiState.collect { snap ->
                    uiSnapshotFlow.value = snap
                    refreshPermissions(snap.transportMode)
                }
            }

            wipeCollectJob?.cancel()
            wipeCollectJob = lifecycleScope.launch {
                binder.wipeEvents.collect {
                    finishAndRemoveTask()
                }
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            isBound = false
            serviceBinder = null
            controller = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        volumeControlStream = AudioManager.STREAM_MUSIC

        refreshPermissions(TransportMode.HOTSPOT_UDP)
        RadioForegroundService.start(this)
        bindRadioService()

        if (missingPermissionsState.isNotEmpty()) {
            permissionLauncher.launch(missingPermissionsState.toTypedArray())
        }

        setContent {
            InterNyetTheme {
                LocalizedContextWrapper(language = appLanguage) {
                    val snapshot by uiSnapshotFlow.collectAsState()
                    WalkieTalkieScreen(
                        snapshot = snapshot,
                        language = appLanguage,
                        missingPermissions = missingPermissionsState,
                        hasMicPermission = hasMicPermissionState,
                        onCycleLanguage = { appLanguage = appLanguage.next() },
                        onSelectTransport = { mode ->
                            refreshPermissions(mode)
                            val missing = PermissionHelper.missingPermissions(
                                this,
                                mode,
                                TransportFactory.isNearbySupported
                            )
                            controller?.switchTransport(mode)
                            if (missing.isNotEmpty()) {
                                permissionLauncher.launch(missing.toTypedArray())
                            }
                        },
                        onSelectChannel = { ch -> controller?.switchChannel(ch) },
                        onApplyPin = { pin -> controller?.updatePin(pin) },
                        onPttPressed = { controller?.onPttPressed() },
                        onPttReleased = { controller?.onPttReleased() },
                        onVolumeChange = { v -> controller?.setVolume(v) },
                        onSquelchChange = { s -> controller?.setSquelch(s) },
                        onToggleMicMute = {
                            controller?.setMicMuted(!uiSnapshotFlow.value.micMuted)
                        },
                        onRequestPermissions = {
                            val missing = PermissionHelper.missingPermissions(
                                this,
                                uiSnapshotFlow.value.transportMode,
                                TransportFactory.isNearbySupported
                            )
                            if (missing.isNotEmpty()) {
                                permissionLauncher.launch(missing.toTypedArray())
                            }
                        },
                        onOpenBluetoothSettings = {
                            startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                        },
                        onOpenWifiSettings = {
                            startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
                        },
                        onRetryTransport = { controller?.retryTransport() },
                        onWipeAndExit = {
                            RadioForegroundService.sendWipeAndExit(this)
                            unbindRadioService()
                            finishAndRemoveTask()
                        }
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPermissions(uiSnapshotFlow.value.transportMode)
    }

    override fun onDestroy() {
        stateCollectJob?.cancel()
        wipeCollectJob?.cancel()
        unbindRadioService()
        super.onDestroy()
    }

    private fun bindRadioService() {
        val intent = Intent(this, RadioForegroundService::class.java)
        bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
    }

    private fun unbindRadioService() {
        if (isBound) {
            try {
                unbindService(serviceConnection)
            } catch (_: IllegalArgumentException) {
            }
            isBound = false
        }
    }

    private fun refreshPermissions(mode: TransportMode = uiSnapshotFlow.value.transportMode) {
        hasMicPermissionState = PermissionHelper.hasMicPermission(this)
        missingPermissionsState = PermissionHelper.missingPermissions(
            context = this,
            mode = mode,
            isNearbySupported = TransportFactory.isNearbySupported
        )
    }
}
