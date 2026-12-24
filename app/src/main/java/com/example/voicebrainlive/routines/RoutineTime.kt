package com.example.voicebrainlive.routines

import java.util.Locale

/** Calendar day numbers are persisted in existing routines, starting with Sunday = 1. */
internal data class RoutineTime(val hour: Int, val minute: Int, val days: List<Int>) {
    val legacyDay: Int get() = when (days) {
        WEEKDAYS -> 8
        WEEKENDS -> 9
        else -> days.singleOrNull() ?: 0
    }

    companion object {
        val DAILY = (1..7).toList()
        val WEEKDAYS = (2..6).toList()
        val WEEKENDS = listOf(1, 7)
        val dayNames = listOf("တနင်္ဂနွေ", "တနင်္လာ", "အင်္ဂါ", "ဗုဒ္ဓဟူး", "ကြာသပတေး", "သောကြာ", "စနေ")

        fun repeatDays(days: List<Int>, fallback: Int): List<Int> =
            days.filter { it in 1..7 }.distinct().sorted().ifEmpty {
                when (fallback) {
                    8 -> WEEKDAYS
                    9 -> WEEKENDS
                    in 1..7 -> listOf(fallback)
                    else -> DAILY
                }
            }

        fun label(days: List<Int>): String = when (days) {
            DAILY -> "နေ့တိုင်း"
            WEEKDAYS -> "တနင်္လာမှ သောကြာအထိ"
            WEEKENDS -> "စနေနဲ့ တနင်္ဂနွေ"
            else -> days.joinToString("၊ ") { dayNames[it - 1] }
        }

        private val names = buildMap {
            listOf("sunday", "monday", "tuesday", "wednesday", "thursday", "friday", "saturday")
                .forEachIndexed { index, name ->
                    put(name, index + 1)
                    put(name.take(3), index + 1)
                    put(dayNames[index], index + 1)
                }
        }

        // Accept a time alone for existing daily tools, but never turn an unknown day into "daily".
        private fun parseDays(value: String): List<Int>? {
            val days = value.removePrefix("every ").removePrefix("on ").removeSuffix("တိုင်း").trim()
            return when (days) {
                "", "daily", "everyday", "day", "နေ့စဉ်", "နေ့" -> DAILY
                "weekdays", "weekday", "ရုံးဖွင့်ရက်", "အလုပ်ရက်", "တနင်္လာမှ သောကြာအထိ", "mon-fri" -> WEEKDAYS
                "weekends", "weekend", "ရုံးပိတ်ရက်", "စနေတနင်္ဂနွေ", "sat-sun" -> WEEKENDS
                else -> days.split(Regex("""\s*(?:,|၊|နဲ့|နှင့်| and )\s*"""))
                    .map { names[it.trim().removeSuffix("နေ့")] ?: return null }
                    .distinct().sorted()
            }
        }

        private val clock = Regex(
            """(.*?)(မနက်|နံနက်|နေ့လယ်|ညနေ|ည)?\s*([0-9]{1,4})(?:(?::|\s*နာရီ\s*)([0-9]{1,2})(?:\s*မိနစ်)?|\s*နာရီ(?:ခွဲ)?)?\s*(am|pm)?(?:\s*မှာ)?"""
        )

        fun parse(value: String): RoutineTime? {
            if (value.length !in 1..128) return null
            val normalized = value.lowercase(Locale.ROOT).replace("\u200b", "").trim()
                .replace(Regex("""\s+"""), " ")
                .map { if (it in '၀'..'၉') '0' + (it - '၀') else it }.joinToString("")
            val match = clock.matchEntire(normalized) ?: return null
            val (prefix, part, digits, minutes, suffix) = match.destructured
            val days = parseDays(prefix.trim().removeSuffix(" at").removePrefix("at ").let { if (it == "at") "" else it }.trim()) ?: return null
            val compact = digits.length > 2
            if (compact && (minutes.isNotEmpty() || "နာရီ" in normalized)) return null
            val number = digits.toInt()
            val hour = if (compact) number / 100 else number
            val minute = when {
                compact -> number % 100
                "နာရီခွဲ" in normalized -> 30
                else -> minutes.toIntOrNull() ?: 0
            }
            val am = part == "မနက်" || part == "နံနက်" || suffix == "am" || (part == "ည" && hour == 12)
            val pm = part == "ညနေ" || part == "နေ့လယ်" || suffix == "pm" || (part == "ည" && hour != 12)
            if (am && pm || (am || pm) && hour !in 1..12 || hour !in 0..23 || minute !in 0..59) return null
            val hour24 = when {
                am -> hour % 12
                pm -> hour % 12 + 12
                else -> hour
            }
            return RoutineTime(hour24, minute, days)
        }
    }
}
