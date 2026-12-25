package xin.ctkqiang.internyet.service

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import xin.ctkqiang.internyet.transport.TransportMode

/**
 * Runtime permission helper covering Android 8 (API 26) through Android 15 (API 35).
 */
object PermissionHelper {

    fun requiredPermissions(mode: TransportMode, isNearbySupported: Boolean): List<String> {
        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }

        if (mode == TransportMode.NEARBY && isNearbySupported) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                perms.add(Manifest.permission.BLUETOOTH_SCAN)
                perms.add(Manifest.permission.BLUETOOTH_ADVERTISE)
                perms.add(Manifest.permission.BLUETOOTH_CONNECT)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                perms.add(Manifest.permission.NEARBY_WIFI_DEVICES)
            } else {
                // Fallback required by Android 8-12 for Wi-Fi/BLE proximity discovery
                perms.add(Manifest.permission.ACCESS_FINE_LOCATION)
            }
        }
        return perms
    }

    fun missingPermissions(
        context: Context,
        mode: TransportMode,
        isNearbySupported: Boolean
    ): List<String> = requiredPermissions(mode, isNearbySupported).filter { perm ->
        ContextCompat.checkSelfPermission(context, perm) != PackageManager.PERMISSION_GRANTED
    }

    fun hasMicPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
}
