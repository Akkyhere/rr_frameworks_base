/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.island

import android.bluetooth.BluetoothDevice
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.Log
import com.android.settingslib.bluetooth.CachedBluetoothDevice

data class IslandBudBattery(
    val left: Int?,
    val right: Int?,
    val caseLevel: Int?,
    val leftCharging: Boolean,
    val rightCharging: Boolean,
    val caseCharging: Boolean,
    val main: Int?,
) {
    val hasPerBud: Boolean get() = left != null || right != null || caseLevel != null

    /** Average of active earbuds, falling back to case then standard Bluetooth battery. */
    fun summaryLevel(): Int? {
        val buds = listOfNotNull(left, right)
        return when {
            buds.isNotEmpty() -> buds.sum() / buds.size
            caseLevel != null -> caseLevel
            else -> main
        }
    }
}

data class IslandBudMeta(
    val battery: IslandBudBattery,
    val iconUri: Uri?,
)

/** Reads Google Fast Pair artwork and per-bud battery metadata from Bluetooth devices. */
object IslandBluetoothMeta {
    /** Reads battery levels and Fast Pair icon URI; call from a background thread. */
    fun readMeta(cached: CachedBluetoothDevice): IslandBudMeta =
        IslandBudMeta(readBattery(cached), cached.device?.let(::mainIconUri))

    private const val TAG = "RRIslandBtMeta"
    private const val DEVICE_IMAGE_SIZE_PX = 256

    fun readBattery(cached: CachedBluetoothDevice): IslandBudBattery {
        val device = cached.device
        val left = readIntMetadata(device, BluetoothDevice.METADATA_UNTETHERED_LEFT_BATTERY)
        val right = readIntMetadata(device, BluetoothDevice.METADATA_UNTETHERED_RIGHT_BATTERY)
        val caseLevel = readIntMetadata(device, BluetoothDevice.METADATA_UNTETHERED_CASE_BATTERY)
        val leftChg = readBoolMetadata(device, BluetoothDevice.METADATA_UNTETHERED_LEFT_CHARGING)
        val rightChg = readBoolMetadata(device, BluetoothDevice.METADATA_UNTETHERED_RIGHT_CHARGING)
        val caseChg = readBoolMetadata(device, BluetoothDevice.METADATA_UNTETHERED_CASE_CHARGING)
        val main = cached.batteryLevel.takeIf { it in 0..100 }
        return IslandBudBattery(left, right, caseLevel, leftChg, rightChg, caseChg, main)
    }

    fun mainIconUri(device: BluetoothDevice): Uri? = try {
        device.getMetadata(BluetoothDevice.METADATA_MAIN_ICON)
            ?.toString(Charsets.UTF_8)
            ?.takeIf { it.isNotBlank() }
            ?.let(Uri::parse)
            ?.takeIf { it.scheme == "content" || it.scheme == "android.resource" }
    } catch (_: RuntimeException) {
        null
    }

    /** Decodes a Fast Pair content/resource icon URI on a background thread. */
    fun decodeArtwork(context: Context, uri: Uri): Bitmap? = try {
        if (uri.scheme == "content") {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) {
            }
        }
        val source = ImageDecoder.createSource(context.contentResolver, uri)
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val largest = maxOf(info.size.width, info.size.height)
            if (largest > DEVICE_IMAGE_SIZE_PX) {
                val scale = DEVICE_IMAGE_SIZE_PX.toFloat() / largest
                decoder.setTargetSize(
                    (info.size.width * scale).toInt().coerceAtLeast(1),
                    (info.size.height * scale).toInt().coerceAtLeast(1),
                )
            }
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    } catch (e: Exception) {
        Log.w(TAG, "Unable to load Bluetooth device artwork", e)
        null
    }

    private fun readIntMetadata(device: BluetoothDevice?, key: Int): Int? = try {
        device?.getMetadata(key)?.toString(Charsets.UTF_8)?.trim()?.toIntOrNull()
            ?.takeIf { it in 0..100 }
    } catch (_: RuntimeException) {
        null
    }

    private fun readBoolMetadata(device: BluetoothDevice?, key: Int): Boolean = try {
        device?.getMetadata(key)?.toString(Charsets.UTF_8)?.trim().equals("true", ignoreCase = true)
    } catch (_: RuntimeException) {
        false
    }
}
