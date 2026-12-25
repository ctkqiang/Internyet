package xin.ctkqiang.internyet.transport

import android.bluetooth.BluetoothManager
import android.content.Context
import android.net.wifi.WifiManager

/**
 * Inspects local hardware radio states without ever attempting to toggle them silently.
 */
object RadioStatusChecker {
    fun check(context: Context): RadioStatus {
        val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val btEnabled = try {
            btManager?.adapter?.isEnabled == true
        } catch (_: SecurityException) {
            false
        }

        val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val wifiEnabled = try {
            wifiManager?.isWifiEnabled == true
        } catch (_: Exception) {
            false
        }

        return RadioStatus(
            bluetoothEnabled = btEnabled,
            wifiEnabled = wifiEnabled
        )
    }
}
