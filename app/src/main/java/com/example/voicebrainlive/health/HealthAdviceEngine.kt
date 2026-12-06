package com.example.voicebrainlive.health

import java.util.Calendar
import java.util.Locale

object HealthAdviceEngine {

    fun generateBurmeseAdvice(
        sleepHours: Double,
        steps: Int,
        activeCalories: Int,
        workoutMinutes: Int,
        avgHeartRate: Int
    ): String = generateGarminAwareAdvice(
        sleepHours = sleepHours,
        steps = steps,
        activeCalories = activeCalories,
        workoutMinutes = workoutMinutes,
        avgHeartRate = avgHeartRate
    )

    fun generateGarminAwareAdvice(
        sleepHours: Double,
        steps: Int,
        activeCalories: Int,
        workoutMinutes: Int,
        avgHeartRate: Int,
        bodyBattery: Int = 0,
        stressScore: Int = 0,
        sleepScore: Int = 0,
        restingHeartRate: Int = 0,
        hrvStatus: String = "",
        spo2: Int = 0
    ): String {
        val calendar = Calendar.getInstance()
        val hour = calendar.get(Calendar.HOUR_OF_DAY)
        val isMorning = hour in 5..11
        val isEvening = hour in 18..23

        val adviceList = mutableListOf<String>()

        // 1. Garmin Body Battery Readiness Advice
        if (bodyBattery in 1..100) {
            when {
                bodyBattery >= 75 -> {
                    adviceList.add("ဘော်ဒီဘက်ထရီ (Body Battery) $bodyBattery/100 ရှိနေလို့ ခန္ဓာကိုယ် စွမ်းအင် အပြည့်အဝ ပြန်ပြည့်နေပါတယ်။ ဒီနေ့ လေ့ကျင့်ခန်းနဲ့ အရေးကြီးအလုပ်တွေကို အားအပြည့်နဲ့ လုပ်ဆောင်နိုင်ပါတယ်။")
                }
                bodyBattery in 45..74 -> {
                    adviceList.add("ဘော်ဒီဘက်ထရီ (Body Battery) $bodyBattery/100 ရှိပြီး စွမ်းအင် အသင့်အတင့် ရှိနေပါတယ်။ အလုပ်နဲ့ အနားယူချိန်ကို မျှတအောင် စီမံပြီး ရေမှန်မှန် သောက်ပေးပါ။")
                }
                else -> {
                    adviceList.add("ဘော်ဒီဘက်ထရီ (Body Battery) $bodyBattery/100 ပဲ ကျန်နေလို့ ခန္ဓာကိုယ် အားအင်နည်းပြီး ပင်ပန်းနေပါတယ်။ ပြင်းထန်တဲ့ လေ့ကျင့်ခန်း ရှောင်ပြီး ဒီနေ့ စောစော အနားယူဖို့ အထူးအကြံပြုပါတယ်။")
                }
            }
        }

        // 2. Sleep Duration & Sleep Score Analysis
        if (sleepHours > 0 || sleepScore > 0) {
            val sleepText = if (sleepHours > 0) String.format(Locale.US, "%.1f", sleepHours) else ""
            val scoreSuffix = if (sleepScore > 0) " (Sleep Score $sleepScore)" else ""
            when {
                (sleepHours >= 7.5) || (sleepHours <= 0.0 && sleepScore >= 80) -> {
                    val prefix = if (sleepText.isNotEmpty()) "အိပ်ချိန် $sleepText နာရီ$scoreSuffix ရှိခဲ့တာကြောင့် " else "အိပ်စက်မှုရမှတ် $sleepScore ရှိတာကြောင့် "
                    adviceList.add("${prefix}လုံလောက်စွာ အနားရထားပြီး ဦးနှောက်နဲ့ ခန္ဓာကိုယ် လန်းဆန်းနေပါတယ်။")
                }
                (sleepHours in 6.0..7.49) || (sleepHours <= 0.0 && sleepScore in 60..79) -> {
                    val prefix = if (sleepText.isNotEmpty()) "အိပ်ချိန် $sleepText နာရီ$scoreSuffix ရှိခဲ့လို့ " else "အိပ်စက်မှုရမှတ် $sleepScore ရှိလို့ "
                    adviceList.add("${prefix}အသင့်အတင့် အနားရထားပါတယ်။ ဒီနေ့ ရေများများ သောက်ပေးပါ။")
                }
                else -> {
                    val prefix = if (sleepText.isNotEmpty()) "အိပ်ချိန် $sleepText နာရီ$scoreSuffix ပဲ ရှိခဲ့တာကြောင့် " else "အိပ်စက်မှုရမှတ် $sleepScore နည်းနေတာကြောင့် "
                    adviceList.add("${prefix}အိပ်ရေးမဝသေးပါ။ ကဖင်းဓာတ် လျှော့သောက်ပြီး ဒီည စောစော အိပ်ရာဝင်ဖို့ အကြံပြုပါတယ်။")
                }
            }
        }

        // 3. Garmin Stress Level Coaching
        if (stressScore in 1..100) {
            when {
                stressScore <= 25 -> {
                    adviceList.add("စိတ်ဖိစီးမှုအမှတ် (Stress) $stressScore သာရှိပြီး စိတ်ရောကိုယ်ပါ တည်ငြိမ်အေးချမ်းနေပါတယ်။")
                }
                stressScore in 26..50 -> {
                    adviceList.add("စိတ်ဖိစီးမှုအမှတ် (Stress) $stressScore နဲ့ ပုံမှန် အနိမ့်ပိုင်း အဆင့်မှာ ကောင်းမွန်စွာ ရှိနေပါတယ်။")
                }
                stressScore in 51..75 -> {
                    adviceList.add("စိတ်ဖိစီးမှုအမှတ် (Stress) $stressScore နဲ့ အနည်းငယ် မြင့်နေပါတယ်။ ခဏနားပြီး အသက်ရှူ လေ့ကျင့်ခန်း ၂ မိနစ်ခန့် လုပ်ပေးပါ။")
                }
                else -> {
                    adviceList.add("စိတ်ဖိစီးမှုအမှတ် (Stress) $stressScore အထိ မြင့်တက်နေပါတယ်။ အလုပ်ခဏရပ်ပြီး ရေသောက်ကာ အသက်ကို ဖြည်းဖြည်းနက်နက် ရှူသွင်းရှူထုတ် လုပ်ပေးပါ။")
                }
            }
        }

        // 4. Steps & Daily Movement Advice
        if (steps > 0 || (sleepHours <= 0.0 && bodyBattery == 0 && stressScore == 0)) {
            when {
                steps >= 8000 -> {
                    adviceList.add("ဒီနေ့ ခြေလှမ်း $steps လျှောက်ထားပြီး လှုပ်ရှားမှု ပန်းတိုင် ပြည့်မြောက်ခဲ့ပါတယ်။ ကျန်းမာရေးအတွက် အရမ်းကောင်းပါတယ်။")
                }
                steps >= 4000 -> {
                    val remaining = 8000 - steps
                    if (isMorning) {
                        adviceList.add("မနက်ခင်းမှာတင် ခြေလှမ်း $steps လျှောက်ထားပြီးပါပြီ။ ဒီနှုန်းအတိုင်းဆို ခြေလှမ်း ၈,၀၀၀ ပန်းတိုင် အလွယ်တကူ ပြည့်ပါလိမ့်မယ်။")
                    } else {
                        adviceList.add("ဒီနေ့ ခြေလှမ်း $steps လျှောက်ထားပါတယ်။ နောက်ထပ် ခြေလှမ်း $remaining လောက် ထပ်လျှောက်ပေးရင် ပန်းတိုင်ပြည့်ပါမယ်။")
                    }
                }
                else -> {
                    if (isMorning) {
                        adviceList.add("မနက်ခင်း အစပိုင်းမှာ ခြေလှမ်း $steps ရှိနေပါပြီ။ တစ်နေ့တာအတွင်း ခြေလှမ်း ၈,၀၀၀ ပြည့်အောင် အချိန်ရတိုင်း ပေါ့ပေါ့ပါးပါး လမ်းလျှောက်ပေးပါ။")
                    } else {
                        adviceList.add("ဒီနေ့ ခြေလှမ်း $steps ပဲ ရှိပါသေးတယ်။ သွေးလည်ပတ်မှု ကောင်းမွန်အောင် ၁၅ မိနစ်ခန့် လမ်းထလျှောက်ပေးပါ။")
                    }
                }
            }
        }

        // 5. Workout & Intensity Minutes Advice
        if (workoutMinutes > 0) {
            val calPart = if (activeCalories > 0) " ကယ်လိုရီ $activeCalories kcal လောင်ကျွမ်းခဲ့ပြီး" else ""
            adviceList.add("လေ့ကျင့်ခန်း $workoutMinutes မိနစ် ပြုလုပ်ထားလို့$calPart ခန္ဓာကိုယ် ကြံ့ခိုင်ရေးအတွက် အထူးကောင်းမွန်ပါတယ်။ ကြွက်သားပြန်လည်အားဖြည့်ဖို့ ရေနဲ့ ပရိုတင်းဓာတ် ဖြည့်တင်းပေးပါ။")
        } else if (isEvening && bodyBattery !in 1..39) {
            adviceList.add("ဒီနေ့ လေ့ကျင့်ခန်း မပြုလုပ်ရသေးပါ။ ညနေပိုင်း ကိုယ်လက်ဆန့်ထုတ်ခြင်း (Stretching) သို့မဟုတ် လမ်းလျှောက်ခြင်း ပေါ့ပေါ့ပါးပါး လုပ်ပေးပါ။")
        }

        // 6. Heart Rate, Resting HR, HRV & SpO2 Insights
        if (restingHeartRate in 35..120) {
            if (restingHeartRate <= 65) {
                adviceList.add("အနားယူချိန် နှလုံးခုန်နှုန်း (Resting HR) $restingHeartRate bpm ရှိပြီး နှလုံးကျန်းမာရေးနဲ့ ပြန်လည်အားဖြည့်မှု ကောင်းမွန်နေပါတယ်။")
            } else if (restingHeartRate >= 80) {
                adviceList.add("အနားယူချိန် နှလုံးခုန်နှုန်း (Resting HR) $restingHeartRate bpm နဲ့ ပုံမှန်ထက် နည်းနည်းမြင့်နေလို့ ရေဓာတ်ဖြည့်ပြီး လုံလောက်အောင် အနားယူပေးပါ။")
            }
        } else if (avgHeartRate > 0) {
            if (avgHeartRate in 55..100) {
                adviceList.add("နှလုံးခုန်နှုန်း $avgHeartRate bpm ရှိပြီး ပုံမှန် ပမာဏအတွင်း ကောင်းမွန်နေပါတယ်။")
            } else if (avgHeartRate > 100) {
                adviceList.add("နှလုံးခုန်နှုန်း $avgHeartRate bpm ဖြစ်ပြီး နည်းနည်း မြင့်နေတာကြောင့် စိတ်အေးအေးထားပြီး နားနားနေနေ နေပေးပါ။")
            }
        }

        if (hrvStatus.isNotBlank()) {
            val hrvLower = hrvStatus.lowercase(Locale.ROOT)
            when {
                hrvLower.contains("unbalanced") || hrvLower.contains("low") || hrvLower.contains("poor") ->
                    adviceList.add("HRV Status ($hrvStatus) အရ ခန္ဓာကိုယ် ပြန်လည်အားဖြည့်ဖို့ လိုအပ်နေတာကြောင့် အိပ်ချိန်နဲ့ အနားယူချိန်ကို ဦးစားပေးပါ။")
                hrvLower.contains("balanced") ->
                    adviceList.add("HRV Status ညီမျှကောင်းမွန်နေပြီး အာရုံကြောစနစ် ပြန်လည်အားဖြည့်မှု အားကောင်းနေပါတယ်။")
            }
        }

        if (spo2 in 70..100 && spo2 < 94) {
            adviceList.add("သွေးတွင်းအောက်ဆီဂျင် (Pulse Ox) ${spo2}% ဖြစ်နေလို့ လေဝင်လေထွက်ကောင်းတဲ့နေရာမှာ အနားယူပြီး အသက်မှန်မှန် ရှူပေးပါ။")
        }

        if (adviceList.isEmpty()) {
            adviceList.add("ရေမှန်မှန်သောက်ပြီး တစ်နေ့တာအတွင်း ပေါ့ပေါ့ပါးပါး ကိုယ်လက်လှုပ်ရှားမှု ပြုလုပ်ပေးပါ။")
        }

        return adviceList.joinToString("\n• ")
    }
}
