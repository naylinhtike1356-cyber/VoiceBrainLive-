package com.example.voicebrainlive.routines

internal object ModeValues {
    fun number(input: String, range: IntRange): Int? {
        val digits = input.trim()
        if (digits.isEmpty() || !digits.all { it in '0'..'9' || it in '၀'..'၉' }) return null
        return digits.toIntOrNull()?.takeIf { it in range }
    }
    fun minutes(input: String) = number(input, 1..180)
    fun end(start: Int, minutes: Int) = (start + minutes) % 1440
    fun duration(start: Int, end: Int) = (end - start + 1440) % 1440
}
