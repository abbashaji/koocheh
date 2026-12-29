package org.koocheh

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/** The runtime permissions discovery needs on this API level. */
internal object BluetoothPermissions {
    /** Without these, scanning and advertising cannot run. */
    private fun radio(): List<String> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        listOf(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_ADVERTISE,
            Manifest.permission.BLUETOOTH_CONNECT,
        )
    } else {
        listOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    /** Asked for together with the radio permissions, but a denial does not block discovery. */
    private fun optional(): List<String> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        listOf(Manifest.permission.POST_NOTIFICATIONS)
    } else {
        emptyList()
    }

    private fun granted(context: Context, permission: String): Boolean =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    fun missing(context: Context): Array<String> =
        (radio() + optional()).filterNot { granted(context, it) }.toTypedArray()

    fun radioGranted(context: Context): Boolean = radio().all { granted(context, it) }
}
