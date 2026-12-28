package com.example.voicebrainlive.routines

import android.app.AlertDialog
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout

internal object GoalConversion {
    fun attach(field: EditText) {
        val parent = field.parent as LinearLayout
        val context = field.context
        val check = Button(context).apply {
            isAllCaps = false
            text = "စာကို အဆင့်ခွဲပြီး စစ်မယ်"
            setOnClickListener {
                val raw = field.text.toString()
                val sequence = GoalPlan.macro(raw)
                if (sequence == null) {
                    field.error = "အချိန်မပါဘဲ အလုပ်တွေကို “ပြီး” နဲ့ ခွဲရေးပါ။ အသေးစိတ်အတွက် လုပ်ချင်တာရေးမယ် ကို သုံးပါ။"
                } else {
                    AlertDialog.Builder(context).setTitle("ဒီအဆင့်တွေကို သုံးမလား")
                        .setMessage(GoalPlan.parse(raw)?.describe())
                        .setPositiveButton("သုံးမယ်") { _, _ -> field.setText(sequence) }
                        .setNegativeButton("ပြန်ပြင်မယ်", null).show()
                }
            }
        }
        parent.addView(check, parent.indexOfChild(field)+1)
    }
}
