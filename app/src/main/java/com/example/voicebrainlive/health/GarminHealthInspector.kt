package com.example.voicebrainlive.health

import android.content.Context
import android.content.Intent
import com.example.voicebrainlive.VoiceBrainAccessibilityService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Garmin Connect Co-Pilot Inspector.
 * Opens Garmin Connect (com.garmin.android.apps.connectmobile), waits for UI cards ("My Day" / "Home" / "At a Glance")
 * to render via AccessibilityService, reads visible and below-the-fold cards, extracts comprehensive Garmin metrics
 * (Body Battery, Stress, Sleep Score & Duration, Heart Rate & Resting HR, Steps, Calories, Intensity Minutes, HRV, SpO2),
 * persists them securely via HealthManager, and delivers actionable Burmese health coaching.
 */
object GarminHealthInspector {

    const val GARMIN_PACKAGE = "com.garmin.android.apps.connectmobile"
    private val GARMIN_ALTERNATE_PACKAGES = listOf(
        "com.garmin.android.apps.connectmobile",
        "com.garmin.connectiq"
    )

    data class GarminMetrics(
        val sleepHours: Double? = null,
        val sleepScore: Int? = null,
        val sleepQuality: String? = null,
        val bedtime: String? = null,
        val wakeTime: String? = null,
        val bodyBattery: Int? = null,
        val stressScore: Int? = null,
        val heartRate: Int? = null,
        val restingHeartRate: Int? = null,
        val steps: Int? = null,
        val activeCalories: Int? = null,
        val workoutMinutes: Int? = null,
        val workoutType: String? = null,
        val hrvStatus: String? = null,
        val spo2: Int? = null
    ) {
        val hasAnyMetric: Boolean
            get() = (sleepHours != null && sleepHours > 0.0) ||
                (sleepScore != null && sleepScore > 0) ||
                (bodyBattery != null && bodyBattery > 0) ||
                (stressScore != null && stressScore > 0) ||
                (heartRate != null && heartRate > 0) ||
                (restingHeartRate != null && restingHeartRate > 0) ||
                (steps != null && steps > 0) ||
                (activeCalories != null && activeCalories > 0) ||
                (workoutMinutes != null && workoutMinutes > 0) ||
                !hrvStatus.isNullOrBlank() ||
                (spo2 != null && spo2 > 0)

        fun mergeWith(other: GarminMetrics): GarminMetrics = GarminMetrics(
            sleepHours = other.sleepHours?.takeIf { it > 0.0 } ?: sleepHours,
            sleepScore = other.sleepScore?.takeIf { it > 0 } ?: sleepScore,
            sleepQuality = other.sleepQuality?.takeIf { it.isNotBlank() } ?: sleepQuality,
            bedtime = other.bedtime?.takeIf { it.isNotBlank() } ?: bedtime,
            wakeTime = other.wakeTime?.takeIf { it.isNotBlank() } ?: wakeTime,
            bodyBattery = other.bodyBattery?.takeIf { it > 0 } ?: bodyBattery,
            stressScore = other.stressScore?.takeIf { it > 0 } ?: stressScore,
            heartRate = other.heartRate?.takeIf { it > 0 } ?: heartRate,
            restingHeartRate = other.restingHeartRate?.takeIf { it > 0 } ?: restingHeartRate,
            steps = other.steps?.takeIf { it > 0 } ?: steps,
            activeCalories = other.activeCalories?.takeIf { it > 0 } ?: activeCalories,
            workoutMinutes = other.workoutMinutes?.takeIf { it > 0 } ?: workoutMinutes,
            workoutType = other.workoutType?.takeIf { it.isNotBlank() } ?: workoutType,
            hrvStatus = other.hrvStatus?.takeIf { it.isNotBlank() } ?: hrvStatus,
            spo2 = other.spo2?.takeIf { it > 0 } ?: spo2
        )
    }

    /**
     * Full workflow: launch Garmin Connect -> wait & inspect UI cards (with bounded gentle scroll) ->
     * persist to HealthManager -> merge with Health Connect -> return Burmese health report + coaching advice.
     */
    suspend fun inspectGarminConnect(
        context: Context,
        target: String? = null,
        launchApp: Boolean = true
    ): String = withContext(Dispatchers.IO) {
        if (!HealthManager.isHealthAssistantEnabled(context)) {
            return@withContext "ကျန်းမာရေး လက်ထောက်စနစ်ကို ပိတ်ထားပါသည်။ Settings တွင် ပြန်ဖွင့်ပေးပါ။"
        }

        val launchIntent = findGarminLaunchIntent(context)
        val isGarminInstalled = launchIntent != null
        if (launchApp && launchIntent != null) {
            try {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launchIntent)
            } catch (_: Exception) {
            }
        }

        val accessService = VoiceBrainAccessibilityService.instance
        var extractedFromScreen = GarminMetrics()

        if (accessService != null) {
            try {
                // Wait for Garmin Connect window to render (up to ~4.5s)
                var activeDump = ""
                if (isGarminInstalled) {
                    for (attempt in 0 until 10) {
                        delay(450L)
                        activeDump = withContext(Dispatchers.Main) { accessService.dumpScreenContents() }
                        if (isGarminActiveDump(activeDump) && countMeaningfulLines(activeDump) >= 4) {
                            break
                        }
                    }
                } else {
                    activeDump = withContext(Dispatchers.Main) { accessService.dumpScreenContents() }
                }

                if (isGarminActiveDump(activeDump)) {
                    extractedFromScreen = extractedFromScreen.mergeWith(parseScreenText(activeDump))

                    // If opened on another tab (e.g. More / Challenges) without health cards, tap Home / My Day once
                    if (!extractedFromScreen.hasAnyMetric && hasHomeTab(activeDump)) {
                        withContext(Dispatchers.Main) {
                            if (!accessService.clickText("Home")) {
                                accessService.clickText("My Day")
                            }
                        }
                        delay(800L)
                        activeDump = withContext(Dispatchers.Main) { accessService.dumpScreenContents() }
                        if (isGarminActiveDump(activeDump)) {
                            extractedFromScreen = extractedFromScreen.mergeWith(parseScreenText(activeDump))
                        }
                    }

                    // Gently scroll down up to 2 times inside Garmin Connect to read below-the-fold cards
                    var scrolledCount = 0
                    for (scrollStep in 0 until 2) {
                        val checkDump = if (scrollStep == 0) activeDump else withContext(Dispatchers.Main) { accessService.dumpScreenContents() }
                        if (!isGarminActiveDump(checkDump)) break
                        val didScroll = withContext(Dispatchers.Main) { accessService.scroll("down") }
                        if (!didScroll) break
                        scrolledCount++
                        delay(700L)
                        val nextDump = withContext(Dispatchers.Main) { accessService.dumpScreenContents() }
                        if (isGarminActiveDump(nextDump)) {
                            extractedFromScreen = extractedFromScreen.mergeWith(parseScreenText(nextDump))
                        } else {
                            break
                        }
                    }

                    // Return Garmin Connect dashboard back to top cleanly
                    if (scrolledCount > 0) {
                        val finalCheck = withContext(Dispatchers.Main) { accessService.dumpScreenContents() }
                        if (isGarminActiveDump(finalCheck)) {
                            withContext(Dispatchers.Main) { accessService.scroll("top") }
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
            }
        }

        if (extractedFromScreen.hasAnyMetric) {
            persistMetrics(context, extractedFromScreen)
        }

        val liveData = HealthManager.fetchHealthDataLive(context)
        val garminExt = HealthManager.fetchGarminExtendedData(context)
        if (HealthManager.hasCombinedHealthData(liveData, garminExt)) {
            return@withContext HealthManager.buildHealthSummaryForData(context, liveData, garminExt, target)
        }

        return@withContext when {
            !isGarminInstalled ->
                "ဖုန်းထဲတွင် Garmin Connect App ထည့်သွင်းထားခြင်း မတွေ့ရသေးပါ။ Play Store မှ Garmin Connect ကို သွင်းထားပါက တိုက်ရိုက် ဝင်ရောက်စစ်ဆေးပြီး အကြံပေးနိုင်ပါသည်။"
            accessService == null ->
                "Garmin Connect App ကို ဖွင့်ပေးလိုက်ပါပြီ။ App ထဲရှိ Body Battery, Stress, Sleep Score နှင့် ကျန်းမာရေးဒေတာများကို တိုက်ရိုက် ဝင်ဖတ်ပြီး အကြံပေးနိုင်ရန် ဖုန်း Settings > Accessibility တွင် 'Voice Brain - Voice Access Service' ကို ဖွင့်ပေးပါ (သို့မဟုတ် Garmin Connect > Settings > Connected Apps > Health Connect ကို ချိတ်ဆက်ပေးပါ)။"
            else ->
                "Garmin Connect App ကို ဝင်ရောက်စစ်ဆေးပြီးပါပြီ။ လောလောဆယ် နာရီမှ ဒေတာ Sync လုပ်နေဆဲ သို့မဟုတ် ဒေတာ မပေါ်သေးပါ။ Garmin နာရီနှင့် Bluetooth ချိတ်ဆက်ပြီး Sync ပြီးသွားချိန်တွင် ပြန်စစ်ခိုင်းနိုင်ပါသည်။"
        }
    }

    /**
     * Non-intrusive capture used by HealthManager.getHealthSummaryLive when Garmin Connect is already visible on screen.
     */
    suspend fun captureIfGarminCurrentlyVisible(context: Context): Boolean {
        if (!HealthManager.isHealthAssistantEnabled(context)) return false
        val service = VoiceBrainAccessibilityService.instance ?: return false
        return try {
            val dump = withContext(Dispatchers.Main) { service.dumpScreenContents() }
            if (!isGarminActiveDump(dump)) return false
            val parsed = parseScreenText(dump)
            if (!parsed.hasAnyMetric) return false
            persistMetrics(context, parsed)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            false
        }
    }

    fun persistMetrics(context: Context, metrics: GarminMetrics): Boolean {
        if (!metrics.hasAnyMetric) return false
        val estCalories = metrics.activeCalories ?: metrics.steps?.takeIf { it > 0 }?.let { (it * 0.04).toInt() }
        return HealthManager.updateGarminHealthData(
            context = context,
            sleepHours = metrics.sleepHours,
            steps = metrics.steps,
            calories = estCalories,
            workoutMinutes = metrics.workoutMinutes,
            workoutType = metrics.workoutType,
            heartRate = metrics.heartRate ?: metrics.restingHeartRate,
            bedtime = metrics.bedtime,
            wakeTime = metrics.wakeTime,
            sleepQuality = metrics.sleepQuality,
            bodyBattery = metrics.bodyBattery,
            stressScore = metrics.stressScore,
            sleepScore = metrics.sleepScore,
            restingHeartRate = metrics.restingHeartRate,
            hrvStatus = metrics.hrvStatus,
            spo2 = metrics.spo2,
            dataSource = HealthManager.SOURCE_GARMIN_CONNECT
        )
    }

    private fun findGarminLaunchIntent(context: Context): Intent? {
        val pm = context.packageManager
        for (pkg in GARMIN_ALTERNATE_PACKAGES) {
            try {
                pm.getLaunchIntentForPackage(pkg)?.let { return it }
            } catch (_: Exception) {
            }
        }
        return null
    }

    private fun isGarminActiveDump(dump: String): Boolean {
        if (dump.isBlank()) return false
        val lower = dump.lowercase(Locale.ROOT)
        return lower.contains("com.garmin.android.apps.connectmobile") ||
            lower.contains("garmin") ||
            (lower.contains("body battery") && (lower.contains("stress") || lower.contains("my day") || lower.contains("in focus")))
    }

    private fun countMeaningfulLines(dump: String): Int =
        dump.lineSequence().count { it.isNotBlank() && !it.startsWith("📱") }

    private fun hasHomeTab(dump: String): Boolean {
        val lower = dump.lowercase(Locale.ROOT)
        return lower.contains("home") || lower.contains("my day")
    }

    /**
     * Parses both raw Accessibility node dumps ([#1] Body Battery (TextView) ...)
     * and compact single-line summaries into structured GarminMetrics.
     */
    fun parseScreenText(rawScreenDump: String): GarminMetrics {
        if (rawScreenDump.isBlank()) return GarminMetrics()

        val tokens = cleanScreenDumpTokens(rawScreenDump)
        val joined = tokens.joinToString(" | ")

        var sleepHours: Double? = null
        var sleepScore: Int? = null
        var sleepQuality: String? = null
        var bodyBattery: Int? = null
        var stressScore: Int? = null
        var heartRate: Int? = null
        var restingHeartRate: Int? = null
        var steps: Int? = null
        var activeCalories: Int? = null
        var workoutMinutes: Int? = null
        var workoutType: String? = null
        var hrvStatus: String? = null
        var spo2: Int? = null

        // ── PASS 1: Inline patterns across combined text ──────────────────
        Regex("""body\s*battery\s*[,:\-]?\s*(\d{1,3})(?:\s*/\s*100)?""", RegexOption.IGNORE_CASE)
            .find(joined)?.groupValues?.getOrNull(1)?.toIntOrNull()
            ?.takeIf { it in 1..100 }?.let { bodyBattery = it }

        Regex("""(?:stress(?:\s*score)?|စိတ်ဖိစီးမှု|스트레스)\s*[,:\-]?\s*(\d{1,3})(?!\s*%)""", RegexOption.IGNORE_CASE)
            .find(joined)?.groupValues?.getOrNull(1)?.toIntOrNull()
            ?.takeIf { it in 1..100 }?.let { stressScore = it }

        Regex("""(?:sleep|slept|အိပ်ချိန်|수면)[^|]{0,24}?(\d{1,2})\s*(?:h|hr|hrs|hours|နာရီ|시간)\s*(\d{1,2})?\s*(?:m|min|mins|minutes|မိနစ်|분)?""", RegexOption.IGNORE_CASE)
            .find(joined)?.let { m ->
                val h = m.groupValues[1].toDoubleOrNull() ?: 0.0
                val min = m.groupValues.getOrNull(2)?.toDoubleOrNull() ?: 0.0
                val total = h + (min / 60.0)
                if (total in 0.5..23.5) sleepHours = total
            }

        Regex("""(?:sleep\s*score|score)\s*[,:\-]?\s*(\d{1,3})""", RegexOption.IGNORE_CASE)
            .find(joined)?.groupValues?.getOrNull(1)?.toIntOrNull()
            ?.takeIf { it in 1..100 }?.let { sleepScore = it }

        Regex("""(?:steps|ခြေလှမ်း|걸음)\s*[,:\-]?\s*([\d,]{1,9})|([\d,]{2,9})\s*(?:steps|ခြေလှမ်း|걸음)""", RegexOption.IGNORE_CASE)
            .findAll(joined).forEach { m ->
                val candidateStr = m.groupValues[1].ifBlank { m.groupValues[2] }.replace(",", "")
                val fullMatch = m.value.lowercase(Locale.ROOT)
                if (!fullMatch.contains("goal")) {
                    val v = candidateStr.toIntOrNull()
                    if (v != null && v in 1..250_000 && steps == null) {
                        steps = v
                    }
                }
            }

        Regex("""(?:resting(?:\s*hr|\s*heart\s*rate)?|rhr)\s*[,:\-]?\s*(\d{2,3})|(\d{2,3})\s*(?:bpm\s*)?resting""", RegexOption.IGNORE_CASE)
            .find(joined)?.let { m ->
                val v = m.groupValues[1].ifBlank { m.groupValues[2] }.toIntOrNull()
                if (v != null && v in 35..130) restingHeartRate = v
            }

        Regex("""(?:heart\s*rate|hr|နှလုံးခုန်နှုန်း|심박수)\s*[,:\-]?\s*(\d{2,3})(?:\s*bpm)?|(\d{2,3})\s*bpm""", RegexOption.IGNORE_CASE)
            .find(joined)?.let { m ->
                val v = m.groupValues[1].ifBlank { m.groupValues[2] }.toIntOrNull()
                if (v != null && v in 35..220) heartRate = v
            }

        Regex("""(?:active\s*calories|calories|ကယ်လိုရီ|칼로리)\s*[,:\-]?\s*([\d,]{1,6})|([\d,]{2,5})\s*(?:kcal|cal)\b""", RegexOption.IGNORE_CASE)
            .find(joined)?.let { m ->
                val v = m.groupValues[1].ifBlank { m.groupValues[2] }.replace(",", "").toIntOrNull()
                if (v != null && v in 5..15_000) activeCalories = v
            }

        Regex("""intensity\s*minutes\s*[,:\-]?\s*(\d{1,4})""", RegexOption.IGNORE_CASE)
            .find(joined)?.groupValues?.getOrNull(1)?.toIntOrNull()
            ?.takeIf { it in 1..1440 }?.let {
                workoutMinutes = it
                workoutType = "Intensity Minutes"
            }

        Regex("""hrv(?:\s*status)?\s*[,:\-]?\s*(balanced|unbalanced|low|poor)""", RegexOption.IGNORE_CASE)
            .find(joined)?.groupValues?.getOrNull(1)?.let { hrvStatus = it.replaceFirstChar { c -> c.uppercase() } }

        Regex("""(?:pulse\s*ox|spo2)\s*[,:\-]?\s*(\d{2,3})\s*%?""", RegexOption.IGNORE_CASE)
            .find(joined)?.groupValues?.getOrNull(1)?.toIntOrNull()
            ?.takeIf { it in 70..100 }?.let { spo2 = it }

        // ── PASS 2: Multi-Node Card Sequence Scanning (Garmin v5 UI) ──────
        for (i in tokens.indices) {
            val label = tokens[i].trim()
            val lower = label.lowercase(Locale.ROOT)
            val window = lookaheadCardTokens(tokens, i + 1, maxLookahead = 4)

            when {
                isCardHeader(lower, "body battery", "ဘော်ဒီဘက်ထရီ", "바디 배터리") -> {
                    if (bodyBattery == null) {
                        bodyBattery = window.firstNotNullOfOrNull { tok ->
                            extractStandaloneInt(tok)?.takeIf { it in 1..100 }
                        }
                    }
                }
                isCardHeader(lower, "stress", "စိတ်ဖိစီးမှု", "스트레스") -> {
                    if (stressScore == null) {
                        stressScore = window.firstNotNullOfOrNull { tok ->
                            extractStandaloneInt(tok)?.takeIf { it in 1..100 }
                        }
                    }
                }
                isCardHeader(lower, "heart rate", "နှလုံးခုန်နှုန်း", "심박수") -> {
                    for (tok in window) {
                        val tokLower = tok.lowercase(Locale.ROOT)
                        if (tokLower.contains("resting")) {
                            Regex("""(\d{2,3})""").find(tok)?.groupValues?.getOrNull(1)?.toIntOrNull()
                                ?.takeIf { it in 35..130 }?.let { if (restingHeartRate == null) restingHeartRate = it }
                        } else if (heartRate == null) {
                            Regex("""^(\d{2,3})(?:\s*bpm)?$""", RegexOption.IGNORE_CASE).find(tok.trim())
                                ?.groupValues?.getOrNull(1)?.toIntOrNull()
                                ?.takeIf { it in 35..220 }?.let { heartRate = it }
                        }
                    }
                }
                isCardHeader(lower, "steps", "ခြေလှမ်း", "걸음") -> {
                    if (steps == null) {
                        steps = window.firstNotNullOfOrNull { tok ->
                            if (tok.contains("goal", ignoreCase = true)) null
                            else Regex("""^([\d,]{1,9})$""").find(tok.trim())
                                ?.groupValues?.getOrNull(1)?.replace(",", "")?.toIntOrNull()
                                ?.takeIf { it in 1..250_000 }
                        }
                    }
                }
                isCardHeader(lower, "sleep", "sleep score", "အိပ်ချိန်", "수면") -> {
                    for (tok in window) {
                        if (sleepHours == null) {
                            val hm = Regex("""(\d{1,2})\s*(?:h|hr|hrs|နာရီ|시간)\s*(\d{1,2})?\s*(?:m|min|mins|မိနစ်|분)?""", RegexOption.IGNORE_CASE).find(tok)
                            if (hm != null) {
                                val h = hm.groupValues[1].toDoubleOrNull() ?: 0.0
                                val m = hm.groupValues.getOrNull(2)?.toDoubleOrNull() ?: 0.0
                                val total = h + (m / 60.0)
                                if (total in 0.5..23.5) sleepHours = total
                            }
                        }
                        if (sleepScore == null) {
                            val sc = Regex("""^(?:score\s*)?(\d{2,3})(?:\s*/\s*100)?$""", RegexOption.IGNORE_CASE)
                                .find(tok.trim())?.groupValues?.getOrNull(1)?.toIntOrNull()
                            if (sc != null && sc in 1..100) sleepScore = sc
                        }
                        if (sleepQuality == null) {
                            val ql = Regex("""\b(excellent|good|fair|poor)\b""", RegexOption.IGNORE_CASE).find(tok)?.value
                            if (ql != null) sleepQuality = ql.replaceFirstChar { it.uppercase() }
                        }
                    }
                }
                isCardHeader(lower, "calories", "active calories", "ကယ်လိုရီ", "칼로리") -> {
                    if (activeCalories == null) {
                        activeCalories = window.firstNotNullOfOrNull { tok ->
                            Regex("""^([\d,]{1,6})(?:\s*(?:kcal|cal))?$""", RegexOption.IGNORE_CASE)
                                .find(tok.trim())?.groupValues?.getOrNull(1)?.replace(",", "")?.toIntOrNull()
                                ?.takeIf { it in 5..15_000 }
                        }
                    }
                }
                isCardHeader(lower, "intensity minutes", "running", "walking", "cycling", "strength", "cardio") -> {
                    if (workoutMinutes == null) {
                        val mins = window.firstNotNullOfOrNull { tok ->
                            Regex("""^(\d{1,4})(?:\s*(?:m|min|mins|minutes))?$""", RegexOption.IGNORE_CASE)
                                .find(tok.trim())?.groupValues?.getOrNull(1)?.toIntOrNull()
                                ?.takeIf { it in 1..600 }
                        }
                        if (mins != null) {
                            workoutMinutes = mins
                            workoutType = label
                        }
                    }
                }
                isCardHeader(lower, "hrv status", "hrv") -> {
                    if (hrvStatus == null) {
                        hrvStatus = window.firstNotNullOfOrNull { tok ->
                            Regex("""\b(balanced|unbalanced|low|poor)\b""", RegexOption.IGNORE_CASE)
                                .find(tok)?.value?.replaceFirstChar { it.uppercase() }
                        }
                    }
                }
                isCardHeader(lower, "pulse ox", "spo2") -> {
                    if (spo2 == null) {
                        spo2 = window.firstNotNullOfOrNull { tok ->
                            Regex("""^(\d{2,3})\s*%?$""").find(tok.trim())
                                ?.groupValues?.getOrNull(1)?.toIntOrNull()
                                ?.takeIf { it in 70..100 }
                        }
                    }
                }
            }
        }

        // Derive sleep quality label from Sleep Score if quality text wasn't explicitly shown
        if (sleepQuality == null && sleepScore != null) {
            sleepQuality = when {
                sleepScore!! >= 85 -> "Excellent"
                sleepScore!! >= 75 -> "Good"
                sleepScore!! >= 60 -> "Fair"
                else -> "Poor"
            }
        }

        return GarminMetrics(
            sleepHours = sleepHours,
            sleepScore = sleepScore,
            sleepQuality = sleepQuality,
            bodyBattery = bodyBattery,
            stressScore = stressScore,
            heartRate = heartRate,
            restingHeartRate = restingHeartRate,
            steps = steps,
            activeCalories = activeCalories,
            workoutMinutes = workoutMinutes,
            workoutType = workoutType,
            hrvStatus = hrvStatus,
            spo2 = spo2
        )
    }

    private val KNOWN_CARD_HEADERS = setOf(
        "body battery", "ဘော်ဒီဘက်ထရီ", "바디 배터리",
        "stress", "စိတ်ဖိစီးမှု", "스트레스",
        "heart rate", "နှလုံးခုန်နှုန်း", "심박수",
        "steps", "ခြေလှမ်း", "걸음",
        "sleep", "sleep score", "အိပ်ချိန်", "수면",
        "calories", "active calories", "ကယ်လိုရီ", "칼로리",
        "intensity minutes", "hrv status", "hrv", "pulse ox", "spo2",
        "respiration", "weight", "hydration", "vo2 max", "training status", "training readiness"
    )

    private fun isCardHeader(lower: String, vararg names: String): Boolean =
        names.any { lower == it || lower.startsWith("$it ") || lower.startsWith("$it:") }

    private fun lookaheadCardTokens(tokens: List<String>, startIdx: Int, maxLookahead: Int): List<String> {
        val result = mutableListOf<String>()
        val end = minOf(tokens.size, startIdx + maxLookahead)
        for (idx in startIdx until end) {
            val candidate = tokens[idx].trim()
            if (candidate.lowercase(Locale.ROOT) in KNOWN_CARD_HEADERS) break
            result += candidate
        }
        return result
    }

    private fun extractStandaloneInt(tok: String): Int? {
        val clean = tok.trim()
            .removeSuffix("/100")
            .removeSuffix("/ 100")
            .trim()
        if (clean.startsWith("+") || clean.startsWith("-")) return null
        return clean.toIntOrNull()
    }

    internal fun cleanScreenDumpTokens(rawScreenDump: String): List<String> {
        val out = mutableListOf<String>()
        for (rawLine in rawScreenDump.lineSequence()) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("📱")) continue
            val cleaned = trimmed
                .replace(Regex("""^\[#\d+\]\s*"""), "")
                .replace(Regex("""\s*\[Pos:\s*-?\d+,\s*-?\d+\]\s*$"""), "")
                .replace(Regex("""\s*\[(?:Clickable|Editable|Scrollable|Checked|Unchecked|Selected|Focused|,|\s)+\]\s*$"""), "")
                .replace(Regex("""\s*\([A-Za-z0-9_$]+\)\s*$"""), "")
                .trim()
            if (cleaned.isNotEmpty() && !cleaned.startsWith("[") && !cleaned.endsWith("]")) {
                out += cleaned
            }
        }
        return out
    }
}
