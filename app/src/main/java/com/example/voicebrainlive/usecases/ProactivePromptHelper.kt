package com.example.voicebrainlive.usecases

object ProactivePromptHelper {

    fun buildPrompt(proactive: String, type: String?, readingMode: String = "summary"): String {
        return when (type) {
            "calendar_partner" -> "PROACTIVE CALENDAR ALERT: $proactive. Skip greetings, start in Burmese."
            "location_home" -> "PROACTIVE LOCATION GREETING: Home. Warm welcome in Burmese."
            "routine_weather" -> "PROACTIVE WEATHER ROUTINE: Tell the user today's weather. You MUST call the 'get_weather' tool (command_type='get_weather') immediately to fetch the forecast, format the result naturally in Burmese, and say it to the user. Start immediately by calling 'get_weather'."
            "routine_health" -> "PROACTIVE HEALTH ROUTINE: It is time for your Samsung Health Smartwatch report! You MUST call the 'get_health_summary' tool (command_type='get_health_summary', target='all') immediately to fetch the user's sleep, activity, workout, and heart rate telemetry. Summarize their health metrics in natural, warm Burmese as a personal assistant, and offer actionable personalized health advice. Start immediately by calling 'get_health_summary'."
            "routine_sleep" -> "PROACTIVE BEDTIME ROUTINE: It is time to sleep and rest! Greet the user in a warm, soothing Burmese voice. Remind them to rest well for good health, call 'get_health_summary' (target='sleep') if they want to review sleep goals, or ask if they'd like quiet relaxation music. Start immediately in warm Burmese."
            "routine_music" -> "PROACTIVE MUSIC ROUTINE: It is time for music. Say to the user in Burmese that it's time for music. Suggest playing some music or ask if they want to listen to something specific. Use the 'play_music' tool (command_type='play_music') if they say yes. Start naturally in Burmese."
            "routine_daily_log" -> "PROACTIVE DAILY LOG ROUTINE: Ask the user if they want to check today's salary record/log. If they want to check it, call the 'get_salary_data' tool. Start naturally in Burmese."
            "routine_reminder" -> "PROACTIVE ROUTINE REMINDER: $proactive. Announce this reminder to the user naturally in Burmese, and ask if they need anything else."
            "routine_command" -> "PROACTIVE ROUTINE COMMAND: $proactive. Announce that you are starting this action, call the corresponding tool if applicable, and report the results. Start naturally in Burmese."
            "messenger_reply" -> {
                var sender = "Someone"
                var message = "a message"
                var appLabel = "Messenger"
                
                if (proactive.startsWith("MESSENGER_REPLY_V2:")) {
                    try {
                        val encoded = proactive.removePrefix("MESSENGER_REPLY_V2:")
                        val decoded = String(android.util.Base64.decode(encoded, android.util.Base64.NO_WRAP))
                        // Format: sender=NAME&msg=TEXT&pkg=PKG&app=APP
                        val pairs = decoded.split("&")
                        sender = pairs.find { it.startsWith("sender=") }?.substringAfter("sender=")?.let {
                            try { java.net.URLDecoder.decode(it, "UTF-8") } catch (_: Exception) { it }
                        } ?: "Someone"
                        message = pairs.find { it.startsWith("msg=") }?.substringAfter("msg=")?.let {
                            try { java.net.URLDecoder.decode(it, "UTF-8") } catch (_: Exception) { it }
                        } ?: "no text"
                        appLabel = pairs.find { it.startsWith("app=") }?.substringAfter("app=")?.let {
                            try { java.net.URLDecoder.decode(it, "UTF-8") } catch (_: Exception) { it }
                        } ?: "Messenger"
                    } catch (e: Exception) {
                        sender = "Participant"
                    }
                } else {
                    // Legacy split
                    val parts = proactive.split(":", limit = 4)
                    sender = parts.getOrNull(1) ?: "Someone"
                    message = parts.getOrNull(2) ?: "a message"
                }

                val replyTool = when {
                    appLabel.equals("WhatsApp", true) -> "send_whatsapp"
                    appLabel.contains("SMS", true) -> "send_sms"
                    appLabel.equals("Messenger", true) -> "send_messenger"
                    else -> null
                }
                com.example.voicebrainlive.notifications.NotificationReading.prompt(appLabel, sender, message, readingMode, replyTool)
            }
            "app_notification" -> {
                var appLabel = "Notification"
                var title = ""
                var message = ""
                
                if (proactive.startsWith("APP_NOTIFICATION_V1:")) {
                    try {
                        val encoded = proactive.removePrefix("APP_NOTIFICATION_V1:")
                        val decoded = String(android.util.Base64.decode(encoded, android.util.Base64.NO_WRAP))
                        val pairs = decoded.split("&")
                        appLabel = pairs.find { it.startsWith("app=") }?.substringAfter("app=")?.let {
                            try { java.net.URLDecoder.decode(it, "UTF-8") } catch (_: Exception) { it }
                        } ?: "App"
                        title = pairs.find { it.startsWith("title=") }?.substringAfter("title=")?.let {
                            try { java.net.URLDecoder.decode(it, "UTF-8") } catch (_: Exception) { it }
                        } ?: ""
                        message = pairs.find { it.startsWith("msg=") }?.substringAfter("msg=")?.let {
                            try { java.net.URLDecoder.decode(it, "UTF-8") } catch (_: Exception) { it }
                        } ?: ""
                    } catch (e: Exception) {
                        message = proactive
                    }
                } else {
                    message = proactive
                }

                com.example.voicebrainlive.notifications.NotificationReading.prompt(appLabel, title, message, readingMode)
            }
            else -> "CRITICAL: SKIP GREETINGS. Content: $proactive"
        }
    }
}
