package com.signagex.ai.info

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import com.signagex.ai.data.model.BatteryInfo
import java.util.Locale

class BatteryInfoCollector(private val context: Context) {

    fun getBatteryInfo(): BatteryInfo {
        val batteryIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?: return BatteryInfo(0f, 0f, 0f)

        val level = batteryIntent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = batteryIntent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        val voltage = batteryIntent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1)
        val temperature = batteryIntent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1)

        val batteryPercent = if (scale > 0) {
            (level.toFloat() / scale.toFloat() * 100).formatFloat("%.2f")
        } else {
            0f
        }

        val formattedVoltage = (voltage.toFloat() / 1000).formatFloat("%.2f")
        val formattedTemperature = (temperature.toFloat() / 10).formatFloat("%.2f")

        return BatteryInfo(
            percentage = batteryPercent,
            voltage = formattedVoltage,
            temperature = formattedTemperature
        )
    }

    private fun Float.formatFloat(format: String): Float = String.format(Locale.US, format, this).toFloat()
}
