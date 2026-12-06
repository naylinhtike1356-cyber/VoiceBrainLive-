package com.example.voicebrainlive.health

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import java.time.ZoneId
import java.time.ZonedDateTime

object HealthManager {
    private const val TAG = "HealthManager"
    private const val KEY_HEALTH_ENABLED = "health_assistant_enabled"
    private const val KEY_LAST_SYNC_TIME = "last_health_sync_time"
    private const val KEY_DATA_SOURCE = "health_data_source"
    private const val SOURCE_HEALTH_CONNECT = "Health Connect / Samsung Health"
    const val SOURCE_GARMIN_CONNECT = "Garmin Connect"

    fun isHealthAssistantEnabled(context: Context): Boolean {
        return HealthSecureStorage.read(context, false) { it.getBoolean(KEY_HEALTH_ENABLED, true) }
    }

    fun setHealthAssistantEnabled(context: Context, enabled: Boolean): Boolean =
        HealthSecureStorage.write(context) { it.putBoolean(KEY_HEALTH_ENABLED, enabled) }

    data class HealthData(
        val sleepHours: Double = 0.0,
        val steps: Int = 0,
        val activeCalories: Int = 0,
        val workoutMinutes: Int = 0,
        val workoutType: String = "",
        val avgHeartRate: Int = 0,
        val lastSyncTime: Long = 0L,
        val sleepQuality: String = "",
        val bedtime: String? = null,
        val wakeTime: String? = null,
        val dataSource: String? = null
    ) {
        val hasAnyData: Boolean
            get() = !dataSource.isNullOrBlank() && lastSyncTime > 0L &&
                (sleepHours > 0.0 || steps > 0 || activeCalories > 0 || workoutMinutes > 0 || avgHeartRate > 0)
    }

    data class GarminExtendedData(
        val bodyBattery: Int = 0,
        val stressScore: Int = 0,
        val sleepScore: Int = 0,
        val restingHeartRate: Int = 0,
        val hrvStatus: String = "",
        val spo2: Int = 0
    ) {
        val hasGarminSpecificData: Boolean
            get() = bodyBattery > 0 || stressScore > 0 || sleepScore > 0 ||
                restingHeartRate > 0 || hrvStatus.isNotBlank() || spo2 > 0
    }

    fun fetchHealthData(context: Context): HealthData {
        return HealthSecureStorage.read(context, HealthData()) { readCachedData(it) }
    }

    fun fetchGarminExtendedData(context: Context): GarminExtendedData {
        return HealthSecureStorage.read(context, GarminExtendedData()) { prefs ->
            GarminExtendedData(
                bodyBattery = prefs.getInt("cached_body_battery", 0),
                stressScore = prefs.getInt("cached_stress_score", 0),
                sleepScore = prefs.getInt("cached_sleep_score", 0),
                restingHeartRate = prefs.getInt("cached_resting_hr", 0),
                hrvStatus = prefs.getString("cached_hrv_status", "") ?: "",
                spo2 = prefs.getInt("cached_spo2", 0)
            )
        }
    }

    private fun readCachedData(prefs: SharedPreferences): HealthData {
        return HealthData(
            sleepHours = prefs.getFloat("cached_sleep_hours", 0f).toDouble(),
            steps = prefs.getInt("cached_steps", 0),
            activeCalories = prefs.getInt("cached_calories", 0),
            workoutMinutes = prefs.getInt("cached_workout_min", 0),
            workoutType = prefs.getString("cached_workout_type", "") ?: "",
            avgHeartRate = prefs.getInt("cached_heart_rate", 0),
            lastSyncTime = prefs.getLong(KEY_LAST_SYNC_TIME, 0L),
            sleepQuality = prefs.getString("cached_sleep_quality", "") ?: "",
            bedtime = prefs.getString("cached_bedtime", null),
            wakeTime = prefs.getString("cached_waketime", null),
            dataSource = prefs.getString(KEY_DATA_SOURCE, null)
        )
    }

    suspend fun fetchHealthDataLive(context: Context): HealthData {
        // An unavailable vault must not lead to live provider collection or a plaintext cache.
        val cached = HealthSecureStorage.read<HealthData?>(context, null) { readCachedData(it) }
            ?: return HealthData()
        return try {
            if (HealthConnectClient.getSdkStatus(context, "com.google.android.apps.healthdata") != HealthConnectClient.SDK_AVAILABLE) {
                return cached
            }
            val client = HealthConnectClient.getOrCreate(context)
            val granted = client.permissionController.getGrantedPermissions()
            val stepsPermission = HealthPermission.getReadPermission(StepsRecord::class)
            val caloriesPermission = HealthPermission.getReadPermission(TotalCaloriesBurnedRecord::class)
            val sleepPermission = HealthPermission.getReadPermission(SleepSessionRecord::class)
            val heartPermission = HealthPermission.getReadPermission(HeartRateRecord::class)
            val canReadSteps = stepsPermission in granted
            val canReadCalories = caloriesPermission in granted
            val canReadSleep = sleepPermission in granted
            val canReadHeart = heartPermission in granted
            if (!canReadSteps && !canReadCalories && !canReadSleep && !canReadHeart) return cached

            val zone = ZoneId.systemDefault()
            val end = ZonedDateTime.now(zone)
            val start = end.minusDays(1)
            val range = TimeRangeFilter.between(start.toInstant(), end.toInstant())
            val aggregateMetrics = buildSet {
                if (canReadSteps) add(StepsRecord.COUNT_TOTAL)
                if (canReadCalories) add(TotalCaloriesBurnedRecord.ENERGY_TOTAL)
            }
            val aggregate = if (aggregateMetrics.isNotEmpty()) {
                client.aggregate(AggregateRequest(metrics = aggregateMetrics, timeRangeFilter = range))
            } else null
            val hcSteps = if (canReadSteps) aggregate?.get(StepsRecord.COUNT_TOTAL)?.toInt() ?: 0 else 0
            val hcCalories = if (canReadCalories) aggregate?.get(TotalCaloriesBurnedRecord.ENERGY_TOTAL)?.inKilocalories?.toInt() ?: 0 else 0

            val sleepStart = end.minusHours(36).toInstant()
            val sleepRecords = if (canReadSleep) client.readRecords(
                ReadRecordsRequest(SleepSessionRecord::class, TimeRangeFilter.between(sleepStart, end.toInstant()))
            ).records else emptyList()
            val latestSleep = sleepRecords.maxByOrNull { it.endTime }
            val hcSleepHours = if (canReadSleep) {
                latestSleep?.let { (it.endTime.toEpochMilli() - it.startTime.toEpochMilli()) / 3_600_000.0 } ?: 0.0
            } else 0.0
            val heartRecords = if (canReadHeart) client.readRecords(
                ReadRecordsRequest(HeartRateRecord::class, range)
            ).records else emptyList()
            val heartSamples = heartRecords.flatMap { it.samples }
            val hcHeartRate = if (canReadHeart) {
                heartSamples.map { it.beatsPerMinute }.average().takeIf { it.isFinite() }?.toInt() ?: 0
            } else 0

            val cacheIsRecent = cached.lastSyncTime > 0L && (System.currentTimeMillis() - cached.lastSyncTime) < 12 * 3_600_000L
            val steps = if (hcSteps > 0) hcSteps else if (cacheIsRecent || !canReadSteps) cached.steps else 0
            val calories = if (hcCalories > 0) hcCalories else if (cacheIsRecent || !canReadCalories) cached.activeCalories else 0
            val sleepHours = if (hcSleepHours > 0.0) hcSleepHours else if (cacheIsRecent || !canReadSleep) cached.sleepHours else 0.0
            val heartRate = if (hcHeartRate > 0) hcHeartRate else if (cacheIsRecent || !canReadHeart) cached.avgHeartRate else 0
            val sourceLabel = if (cached.dataSource?.contains("Garmin", ignoreCase = true) == true && cacheIsRecent) {
                if (hcSteps > 0 || hcSleepHours > 0.0 || hcHeartRate > 0) "Garmin Connect + Health Connect" else cached.dataSource
            } else {
                SOURCE_HEALTH_CONNECT
            }

            val merged = cached.copy(
                sleepHours = sleepHours,
                steps = steps,
                activeCalories = calories,
                avgHeartRate = heartRate,
                lastSyncTime = System.currentTimeMillis(),
                dataSource = sourceLabel
            )
            val saved = updateCachedHealthData(
                context,
                sleepHours = sleepHours.takeIf { it > 0 },
                steps = steps.takeIf { it > 0 },
                calories = calories.takeIf { it > 0 },
                heartRate = heartRate.takeIf { it > 0 },
                dataSource = sourceLabel ?: SOURCE_HEALTH_CONNECT
            )
            if (saved) merged else cached
        } catch (e: Exception) {
            Log.w(TAG, "Live Health Connect read unavailable")
            cached
        }
    }

    fun requiredHealthPermissions(): Set<String> = setOf(
        HealthPermission.getReadPermission(StepsRecord::class),
        HealthPermission.getReadPermission(TotalCaloriesBurnedRecord::class),
        HealthPermission.getReadPermission(SleepSessionRecord::class),
        HealthPermission.getReadPermission(HeartRateRecord::class)
    )

    fun updateCachedHealthData(
        context: Context,
        sleepHours: Double? = null,
        steps: Int? = null,
        calories: Int? = null,
        workoutMinutes: Int? = null,
        heartRate: Int? = null,
        bedtime: String? = null,
        wakeTime: String? = null,
        sleepQuality: String? = null,
        dataSource: String = "Samsung Health notification"
    ): Boolean = HealthSecureStorage.write(context) { editor ->
        sleepHours?.let { editor.putFloat("cached_sleep_hours", it.toFloat()) }
        steps?.let { editor.putInt("cached_steps", it) }
        calories?.let { editor.putInt("cached_calories", it) }
        workoutMinutes?.let { editor.putInt("cached_workout_min", it) }
        heartRate?.let { editor.putInt("cached_heart_rate", it) }
        bedtime?.let { editor.putString("cached_bedtime", it) }
        wakeTime?.let { editor.putString("cached_waketime", it) }
        sleepQuality?.let { editor.putString("cached_sleep_quality", it) }
        editor.putLong(KEY_LAST_SYNC_TIME, System.currentTimeMillis())
        editor.putString(KEY_DATA_SOURCE, dataSource)
    }

    fun updateGarminHealthData(
        context: Context,
        sleepHours: Double? = null,
        steps: Int? = null,
        calories: Int? = null,
        workoutMinutes: Int? = null,
        workoutType: String? = null,
        heartRate: Int? = null,
        bedtime: String? = null,
        wakeTime: String? = null,
        sleepQuality: String? = null,
        bodyBattery: Int? = null,
        stressScore: Int? = null,
        sleepScore: Int? = null,
        restingHeartRate: Int? = null,
        hrvStatus: String? = null,
        spo2: Int? = null,
        dataSource: String = SOURCE_GARMIN_CONNECT
    ): Boolean = HealthSecureStorage.write(context) { editor ->
        sleepHours?.let { editor.putFloat("cached_sleep_hours", it.toFloat()) }
        steps?.let { editor.putInt("cached_steps", it) }
        calories?.let { editor.putInt("cached_calories", it) }
        workoutMinutes?.let { editor.putInt("cached_workout_min", it) }
        workoutType?.let { editor.putString("cached_workout_type", it) }
        heartRate?.let { editor.putInt("cached_heart_rate", it) }
        bedtime?.let { editor.putString("cached_bedtime", it) }
        wakeTime?.let { editor.putString("cached_waketime", it) }
        sleepQuality?.let { editor.putString("cached_sleep_quality", it) }
        bodyBattery?.let { editor.putInt("cached_body_battery", it) }
        stressScore?.let { editor.putInt("cached_stress_score", it) }
        sleepScore?.let { editor.putInt("cached_sleep_score", it) }
        restingHeartRate?.let { editor.putInt("cached_resting_hr", it) }
        hrvStatus?.let { editor.putString("cached_hrv_status", it) }
        spo2?.let { editor.putInt("cached_spo2", it) }
        editor.putLong(KEY_LAST_SYNC_TIME, System.currentTimeMillis())
        editor.putString(KEY_DATA_SOURCE, dataSource)
    }

    /**
     * Parses notifications from Samsung Health, Garmin Connect, or Health Connect
     */
    fun parseAndSaveFromNotification(context: Context, title: String, text: String): Boolean =
        parseAndSaveFromNotification(context, title, text, null)

    fun parseAndSaveFromNotification(
        context: Context,
        title: String,
        text: String,
        packageName: String?
    ): Boolean {
        if (!isHealthAssistantEnabled(context)) return false
        val combined = "$title $text".trim()
        if (combined.isBlank()) return false

        val isGarminSource = packageName?.contains("garmin", ignoreCase = true) == true ||
            combined.contains("garmin", ignoreCase = true) ||
            combined.contains("body battery", ignoreCase = true)
        val source = if (isGarminSource) "Garmin Connect notification" else "Samsung Health notification"

        var updated = false

        val sleepRegex = Regex("""(?:sleep|slept|အိပ်ချိန်)\s*:?\s*(\d{1,2})\s*(?:h|hrs|hr|hours|နာရီ)\s*(\d{1,2})?\s*(?:m|min|mins|minutes|မိနစ်)?""", RegexOption.IGNORE_CASE)
        val sleepMatch = sleepRegex.find(combined)
        if (sleepMatch != null) {
            val hours = sleepMatch.groupValues[1].toDoubleOrNull() ?: 0.0
            val mins = sleepMatch.groupValues.getOrNull(2)?.toDoubleOrNull() ?: 0.0
            val totalSleep = hours + (mins / 60.0)
            if (totalSleep > 0.0 && totalSleep < 24.0) {
                updated = updateCachedHealthData(context, sleepHours = totalSleep, dataSource = source) || updated
            }
        }

        val stepsRegex = Regex("""(?:steps?|ခြေလှမ်း)\s*:?\s*([\d,]+)""", RegexOption.IGNORE_CASE)
        val stepsMatch = stepsRegex.find(combined)
        if (stepsMatch != null) {
            val cleanStr = stepsMatch.groupValues[1].replace(",", "")
            val parsedSteps = cleanStr.toIntOrNull()
            if (parsedSteps != null && parsedSteps > 0) {
                val estimatedCalories = (parsedSteps * 0.04).toInt()
                updated = updateCachedHealthData(context, steps = parsedSteps, calories = estimatedCalories, dataSource = source) || updated
            }
        }

        val hrRegex = Regex("""(?:heart rate|bpm|နှလုံးခုန်နှုန်း)\s*:?\s*(\d{2,3})|(\d{2,3})\s*bpm""", RegexOption.IGNORE_CASE)
        val hrMatch = hrRegex.find(combined)
        if (hrMatch != null) {
            val hrStr = hrMatch.groupValues[1].ifBlank { hrMatch.groupValues[2] }
            val hr = hrStr.toIntOrNull()
            if (hr != null && hr in 40..220) {
                updated = updateCachedHealthData(context, heartRate = hr, dataSource = source) || updated
            }
        }

        val bbMatch = Regex("""body\s*battery\s*:?\s*(\d{1,3})""", RegexOption.IGNORE_CASE).find(combined)
        if (bbMatch != null) {
            val bb = bbMatch.groupValues[1].toIntOrNull()
            if (bb != null && bb in 1..100) {
                updated = updateGarminHealthData(context, bodyBattery = bb, dataSource = "Garmin Connect notification") || updated
            }
        }

        val stressMatch = Regex("""stress(?:\s*score)?\s*:?\s*(\d{1,3})""", RegexOption.IGNORE_CASE).find(combined)
        if (stressMatch != null) {
            val stress = stressMatch.groupValues[1].toIntOrNull()
            if (stress != null && stress in 1..100) {
                updated = updateGarminHealthData(context, stressScore = stress, dataSource = source) || updated
            }
        }

        val sleepScoreMatch = Regex("""sleep\s*score\s*:?\s*(\d{1,3})""", RegexOption.IGNORE_CASE).find(combined)
        if (sleepScoreMatch != null) {
            val sc = sleepScoreMatch.groupValues[1].toIntOrNull()
            if (sc != null && sc in 1..100) {
                updated = updateGarminHealthData(context, sleepScore = sc, dataSource = source) || updated
            }
        }

        return updated
    }

    fun hasCombinedHealthData(data: HealthData, garmin: GarminExtendedData): Boolean =
        !data.dataSource.isNullOrBlank() && data.lastSyncTime > 0L &&
            (data.hasAnyData || garmin.hasGarminSpecificData)

    suspend fun getHealthSummaryLive(context: Context, target: String? = null): String {
        GarminHealthInspector.captureIfGarminCurrentlyVisible(context)
        val data = fetchHealthDataLive(context)
        val garmin = fetchGarminExtendedData(context)
        if (!hasCombinedHealthData(data, garmin)) {
            return unavailableMessage("Garmin Connect / Samsung Health / Health Connect မှ အတည်ပြုထားသော data မရရှိသေးပါ။")
        }
        val missingMetric = missingMetricMessage(data, garmin, target)
        if (missingMetric != null) return missingMetric
        return buildHealthSummary(context, data, garmin, target)
    }

    fun getHealthSummary(context: Context, target: String? = null): String {
        val data = fetchHealthData(context)
        val garmin = fetchGarminExtendedData(context)
        if (!hasCombinedHealthData(data, garmin)) {
            return unavailableMessage("Garmin Connect / Samsung Health / Health Connect permission သို့မဟုတ် data မရရှိသေးပါ။")
        }
        val missingMetric = missingMetricMessage(data, garmin, target)
        if (missingMetric != null) return missingMetric
        return buildHealthSummary(context, data, garmin, target)
    }

    internal fun buildHealthSummaryForData(
        context: Context,
        data: HealthData,
        garmin: GarminExtendedData = fetchGarminExtendedData(context),
        target: String? = null
    ): String = buildHealthSummary(context, data, garmin, target)

    private fun unavailableMessage(reason: String): String =
        "ကျန်းမာရေးဒေတာ အမှန်တကယ် မရရှိသေးပါ။ $reason နမူနာ/default ဒေတာကို မပြပါ။"

    private fun missingMetricMessage(data: HealthData, garmin: GarminExtendedData, target: String?): String? {
        return when (target?.lowercase()?.trim()) {
            "sleep", "အိပ်ချိန်" -> if (data.sleepHours <= 0.0 && garmin.sleepScore <= 0) unavailableMessage("Sleep session မတွေ့ပါ။") else null
            "activity", "steps", "ခြေလှမ်း", "လှုပ်ရှားမှု" -> if (data.steps <= 0 && data.activeCalories <= 0) unavailableMessage("Steps/activity record မတွေ့ပါ။") else null
            "workout", "exercise", "လေ့ကျင့်ခန်း" -> if (data.workoutMinutes <= 0) unavailableMessage("Workout record မတွေ့ပါ။") else null
            "body_battery", "body battery", "ဘော်ဒီဘက်ထရီ" -> if (garmin.bodyBattery <= 0) unavailableMessage("Garmin Body Battery ဒေတာ မတွေ့ပါ။") else null
            "stress", "စိတ်ဖိစီးမှု" -> if (garmin.stressScore <= 0) unavailableMessage("Stress ဒေတာ မတွေ့ပါ။") else null
            else -> null
        }
    }

    private fun buildHealthSummary(
        context: Context,
        data: HealthData,
        garmin: GarminExtendedData,
        target: String? = null
    ): String {
        val advice = HealthAdviceEngine.generateGarminAwareAdvice(
            sleepHours = data.sleepHours,
            steps = data.steps,
            activeCalories = data.activeCalories,
            workoutMinutes = data.workoutMinutes,
            avgHeartRate = data.avgHeartRate,
            bodyBattery = garmin.bodyBattery,
            stressScore = garmin.stressScore,
            sleepScore = garmin.sleepScore,
            restingHeartRate = garmin.restingHeartRate,
            hrvStatus = garmin.hrvStatus,
            spo2 = garmin.spo2
        )

        val timeStr = SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date())
        val sleepTimeFormatted = String.format(Locale.US, "%.1f", data.sleepHours)
        val isGarmin = data.dataSource?.contains("Garmin", ignoreCase = true) == true || garmin.hasGarminSpecificData
        val providerTitle = if (isGarmin) "Garmin Connect" else "Smartwatch Health"

        return when (target?.lowercase()?.trim()) {
            "sleep", "အိပ်ချိန်" -> {
                val bedtimeInfo = if (data.bedtime != null && data.wakeTime != null) {
                    "\n- ဝင်ချိန် / နိုးချိန်: ${data.bedtime} မှ ${data.wakeTime}"
                } else ""
                val scoreLine = if (garmin.sleepScore > 0) "\n- အိပ်စက်မှုရမှတ် (Sleep Score): ${garmin.sleepScore}/100" else ""
                val hrVal = if (garmin.restingHeartRate > 0) garmin.restingHeartRate else data.avgHeartRate
                """
                === 💤 $providerTitle: အိပ်ချိန် အခြေအနေ ($timeStr) ===
                - အရင်းအမြစ်: ${data.dataSource ?: "မသိရှိပါ"}
                - ညဉ့်အိပ်ချိန်: $sleepTimeFormatted နာရီ$bedtimeInfo$scoreLine
                - အိပ်စက်မှု အရည်အသွေး: ${data.sleepQuality.ifBlank { "ပုံမှန်" }}
                - အနားယူချိန် နှလုံးခုန်နှုန်း: $hrVal bpm
                
                [ကျန်းမာရေး အကြံပြုချက်]:
                • $advice
                """.trimIndent()
            }
            "activity", "steps", "ခြေလှမ်း", "လှုပ်ရှားမှု" -> {
                val bbLine = if (garmin.bodyBattery > 0) "\n- ဘော်ဒီဘက်ထရီ (Body Battery): ${garmin.bodyBattery}/100" else ""
                """
                === 🚶‍♂️ $providerTitle: တနေ့တာ လှုပ်ရှားမှု ($timeStr) ===
                - အရင်းအမြစ်: ${data.dataSource ?: "မသိရှိပါ"}
                - ခြေလှမ်း ပမာဏ: ${data.steps} လှမ်း
                - လောင်ကျွမ်း ကယ်လိုရီ: ${data.activeCalories} kcal
                - နှလုံးခုန်နှုန်း: ${data.avgHeartRate} bpm$bbLine
                
                [ကျန်းမာရေး အကြံပြုချက်]:
                • $advice
                """.trimIndent()
            }
            "workout", "exercise", "လေ့ကျင့်ခန်း" -> {
                """
                === 🏋️‍♀️ $providerTitle: လေ့ကျင့်ခန်း အခြေအနေ ($timeStr) ===
                - အရင်းအမြစ်: ${data.dataSource ?: "မသိရှိပါ"}
                - လေ့ကျင့်ခန်း အမျိုးအစား: ${data.workoutType.ifBlank { "Intensity / Activity" }}
                - လေ့ကျင့်ခန်း ပြုလုပ်ချိန်: ${data.workoutMinutes} မိနစ်
                - လောင်ကျွမ်း ကယ်လိုရီ: ${data.activeCalories} kcal
                
                [ကျန်းမာရေး အကြံပြုချက်]:
                • $advice
                """.trimIndent()
            }
            else -> {
                val lines = mutableListOf<String>()
                lines += "=== ⌚ $providerTitle ကျန်းမာရေး အနှစ်ချုပ် ($timeStr) ==="
                lines += "- 📌 အရင်းအမြစ်: ${data.dataSource ?: "မသိရှိပါ"}"
                if (garmin.bodyBattery > 0) {
                    lines += "- ⚡ ဘော်ဒီဘက်ထရီ (Body Battery): ${garmin.bodyBattery}/100"
                }
                if (garmin.stressScore > 0) {
                    lines += "- 🧘 စိတ်ဖိစီးမှု (Stress): ${garmin.stressScore}/100"
                }
                if (data.sleepHours > 0.0 || garmin.sleepScore > 0) {
                    val qualParts = listOfNotNull(
                        garmin.sleepScore.takeIf { it > 0 }?.let { "Score $it" },
                        data.sleepQuality.takeIf { it.isNotBlank() }
                    ).joinToString(", ")
                    val qualSuffix = if (qualParts.isNotBlank()) " ($qualParts)" else ""
                    lines += "- 💤 ညဉ့်အိပ်ချိန်: $sleepTimeFormatted နာရီ$qualSuffix"
                }
                if (data.steps > 0 || data.activeCalories > 0) {
                    lines += "- 🚶‍♂️ ခြေလှမ်း ပမာဏ: ${data.steps} လှမ်း (ကယ်လိုရီ: ${data.activeCalories} kcal)"
                }
                if (data.workoutMinutes > 0) {
                    val wType = if (data.workoutType.isNotBlank()) " (${data.workoutType})" else ""
                    lines += "- 🏋️‍♀️ လေ့ကျင့်ခန်း: ${data.workoutMinutes} မိနစ်$wType"
                }
                if (data.avgHeartRate > 0 || garmin.restingHeartRate > 0) {
                    val hrMain = if (data.avgHeartRate > 0) "${data.avgHeartRate} bpm" else "${garmin.restingHeartRate} bpm"
                    val rhrExtra = if (garmin.restingHeartRate > 0 && data.avgHeartRate > 0) " (Resting: ${garmin.restingHeartRate} bpm)" else ""
                    lines += "- ❤️ နှလုံးခုန်နှုန်း: $hrMain$rhrExtra"
                }
                if (garmin.hrvStatus.isNotBlank()) {
                    lines += "- 📊 HRV Status: ${garmin.hrvStatus}"
                }
                if (garmin.spo2 > 0) {
                    lines += "- 🫁 သွေးတွင်းအောက်ဆီဂျင် (Pulse Ox): ${garmin.spo2}%"
                }
                lines += ""
                lines += "[ကျန်းမာရေး အကြံပြုချက်များ]:"
                lines += "• $advice"
                lines.joinToString("\n")
            }
        }
    }
}
