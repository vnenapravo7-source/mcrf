package org.mcrf.client

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import java.io.File
import java.io.IOException

/** Device sensors, not a temperature attributed to the MCRF process. */
data class ResourceMonitorTemperature(
    val batteryCelsius: Double? = null,
    val cpuCelsius: Double? = null,
    val thermalStatus: Int? = null,
)

internal object ResourceMonitorTemperatureValues {
    fun battery(tenths: Int?): Double? = tenths?.div(10.0)?.takeIf { it.isFinite() && it in -40.0..100.0 }
    fun cpu(millidegrees: String?): Double? = millidegrees?.trim()?.toDoubleOrNull()?.div(1000.0)
        ?.takeIf { it.isFinite() && it in -40.0..150.0 }
    fun cpuSensor(type: String) = Regex("cpu(?:ss)?(?:[-_0-9].*)?", RegexOption.IGNORE_CASE).matches(type.trim())
    fun status(value: Int?): Int? = value?.takeIf { it in 0..6 }
}

/** No root, shell, network, listeners or extra worker. One bounded discovery, at most 16 CPU sensors. */
internal class ResourceMonitorTemperatureSource {
    private var cpuFiles: List<File>? = null
    private var previousMs: Long? = null
    private var cached = ResourceMonitorTemperature()

    fun read(context: Context?, nowMs: Long): ResourceMonitorTemperature {
        if (context == null) return ResourceMonitorTemperature()
        if (previousMs?.let { nowMs >= it && nowMs - it < 5000 } == true) return cached
        previousMs = nowMs
        val battery = try { context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }
            catch (_: SecurityException) { null }
        val batteryTemperature = battery?.takeIf {
            it.getBooleanExtra(BatteryManager.EXTRA_PRESENT, true) && it.hasExtra(BatteryManager.EXTRA_TEMPERATURE)
        }?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        val status = try { context.getSystemService(PowerManager::class.java)?.currentThermalStatus }
            catch (_: SecurityException) { null } catch (_: IllegalStateException) { null }
        if (cpuFiles == null) cpuFiles = (0 until 128).asSequence().map { File("/sys/class/thermal/thermal_zone$it") }
            .filter { ResourceMonitorTemperatureValues.cpuSensor(readSmall(File(it, "type")) ?: "") }
            .map { File(it, "temp") }.take(16).toList()
        cached = ResourceMonitorTemperature(
            ResourceMonitorTemperatureValues.battery(batteryTemperature),
            cpuFiles.orEmpty().mapNotNull { ResourceMonitorTemperatureValues.cpu(readSmall(it)) }.maxOrNull(),
            ResourceMonitorTemperatureValues.status(status),
        )
        return cached
    }

    private fun readSmall(file: File): String? = try {
        file.inputStream().use { input ->
            val bytes = ByteArray(65)
            val count = input.read(bytes)
            if (count in 1..64) String(bytes, 0, count, Charsets.US_ASCII).trim() else null
        }
    } catch (_: IOException) { null } catch (_: SecurityException) { null }
}
