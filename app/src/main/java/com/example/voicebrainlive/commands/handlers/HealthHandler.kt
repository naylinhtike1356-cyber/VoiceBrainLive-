package com.example.voicebrainlive.commands.handlers

import android.content.Context
import com.example.voicebrainlive.health.GarminHealthInspector
import com.example.voicebrainlive.health.HealthManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class HealthHandler(private val context: Context) {

    suspend fun execute(commandType: String, target: String?, value: String?): String {
        return withContext(Dispatchers.IO) {
            when (commandType.lowercase().trim()) {
                "inspect_garmin_connect", "check_garmin_health", "garmin_health" -> {
                    GarminHealthInspector.inspectGarminConnect(context, target ?: value, launchApp = true)
                }
                "get_body_battery", "body_battery" -> {
                    val garminExt = HealthManager.fetchGarminExtendedData(context)
                    if (garminExt.bodyBattery > 0) {
                        HealthManager.getHealthSummaryLive(context, "all")
                    } else {
                        GarminHealthInspector.inspectGarminConnect(context, "body_battery", launchApp = true)
                    }
                }
                "get_stress_data", "stress" -> {
                    val garminExt = HealthManager.fetchGarminExtendedData(context)
                    if (garminExt.stressScore > 0) {
                        HealthManager.getHealthSummaryLive(context, "all")
                    } else {
                        GarminHealthInspector.inspectGarminConnect(context, "stress", launchApp = true)
                    }
                }
                "get_health_summary", "health_summary", "get_health_data", "health" -> {
                    val queryTarget = target ?: value
                    if (queryTarget?.contains("garmin", ignoreCase = true) == true ||
                        queryTarget?.contains("germin", ignoreCase = true) == true ||
                        queryTarget?.contains("ဂါမင်") == true
                    ) {
                        GarminHealthInspector.inspectGarminConnect(context, "all", launchApp = true)
                    } else {
                        HealthManager.getHealthSummaryLive(context, queryTarget)
                    }
                }
                "get_sleep_data", "sleep_summary", "sleep" -> {
                    HealthManager.getHealthSummaryLive(context, "sleep")
                }
                "get_activity_data", "steps_summary", "steps" -> {
                    HealthManager.getHealthSummaryLive(context, "activity")
                }
                "get_workout_data", "workout_summary", "workout" -> {
                    HealthManager.getHealthSummaryLive(context, "workout")
                }
                else -> {
                    HealthManager.getHealthSummaryLive(context, target ?: value)
                }
            }
        }
    }
}
