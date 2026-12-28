package com.beacon.wifidirect

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

// docs/08 §8: a real, separate platform gap from BlePermissions', not an oversight.
// Wi-Fi Direct discovery has required location permission since before NEARBY_WIFI_DEVICES
// existed at all (API 33); BLE's own move off location permission (API 31, see
// BlePermissions) doesn't cover this. D-087: asked for once, right after the Bluetooth
// gate (BeaconApp), because receiving needs it too (the receiver hosts the group, D-078);
// the attach button still asks on demand if it was denied. Not part of the gate itself:
// chat works without it.
object WifiDirectPermissions {

    fun required(): Array<String> =
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ->
                arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES)
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
            else -> emptyArray()
        }

    fun allGranted(context: Context): Boolean =
        required().all { permission ->
            ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
        }
}
