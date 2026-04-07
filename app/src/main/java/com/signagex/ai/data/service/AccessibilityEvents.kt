package com.signagex.ai.data.service

import android.accessibilityservice.AccessibilityService
import android.util.Log

object AccessibilityEvents {
    private const val TAG = "AccessibilityEvents"
    fun handleEvent(service: GestureDispatchService, command: String) {
        try {
            when {
                command.startsWith("input keyevent 4") -> {
                    service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                }

                command.startsWith("input keyevent 3") -> {
                    service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
                }

                command.startsWith("input tap") -> {
                    // CLICK
                    val parts = command.split(" ")
                    if (parts.size >= 3) {
                        val x = parts[2].toDoubleOrNull()?.toInt() ?: return
                        val y = parts[3].toDoubleOrNull()?.toInt() ?: return
                        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) {
                            service.simulateGesture(x, y, null, null, 100)
                        }
                    }
                }

                command.startsWith("input swipe") -> {
                    val parts = command.split(" ")
                    if (parts.size >= 5) {
                        val x1 = parts[2].toDoubleOrNull()?.toInt() ?: return
                        val y1 = parts[3].toDoubleOrNull()?.toInt() ?: return
                        val x2 = parts[4].toDoubleOrNull()?.toInt() ?: return
                        val y2 = parts[5].toDoubleOrNull()?.toInt() ?: return
                        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) {
                            service.simulateGesture(x1, y1, x2, y2, 300)
                        }
                    }
                }

                command.startsWith("input text") -> {
                    val textMatch = Regex("input text \"(.+)\"").find(command)
                    textMatch?.groupValues?.get(1)?.let { text ->
                        service.enterText(text)
                    }
                }

                else -> {
                    Log.d(TAG, "Command not supported via accessibility: $command")
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error executing command via accessibility: $command", e)
        }
    }
}