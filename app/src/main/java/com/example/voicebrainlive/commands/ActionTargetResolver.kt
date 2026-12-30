package com.example.voicebrainlive.commands

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import com.example.voicebrainlive.ScreenElementMatcher
import com.example.voicebrainlive.SettingsActivity
import com.example.voicebrainlive.VoiceBrainAccessibilityService
import com.example.voicebrainlive.memory.VoiceBrainDatabase
import com.example.voicebrainlive.notion.NotionClient
import com.example.voicebrainlive.messenger.UnifiedNotificationListenerService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/** Resolve before approval, then execute stable IDs only. No fuzzy/ambient recipient fallback. */
object ActionTargetResolver {
    fun phone(raw: String): String? {
        val digits = raw.replace(Regex("[\\u200B\\u00a0\\u202f\\u2009]"),"").map { ch -> if (ch in '၀'..'၉') ('0'.code + ch.code - '၀'.code).toChar() else ch }.joinToString("")
        val number = digits.replace(Regex("[ ()-]"), "")
        return number.takeIf { it.matches(Regex("\\+?[0-9]{8,15}")) }
    }

    private data class PhoneTarget(val number: String, val id: String, val label: String, val revision: Long = 0)
    private fun parseQuickIndex(raw: String): Int? {
        val cleaned = raw.trim().lowercase(java.util.Locale.ROOT)
            .replace("၀", "0").replace("၁", "1").replace("၂", "2")
            .replace("၃", "3").replace("၄", "4").replace("၅", "5")
            .replace("၆", "6").replace("၇", "7").replace("၈", "8").replace("၉", "9")
            .replace(Regex("^(?:number|no\\.?|နံပါတ်|အမှတ်)\\s*"), "")
            .trim()
        return cleaned.toIntOrNull()?.takeIf { it >= 1 }
    }

    private val contactSpacing = Regex("[\\s\\u200B]+")
    internal fun normalizedContactName(name: String): String =
        java.text.Normalizer.normalize(name.trim(), java.text.Normalizer.Form.NFC)
            .replace(contactSpacing, " ").trim()

    private fun resolvePhone(context: Context, raw: String, allowAlias: Boolean = true): PhoneTarget? {
        val trimmed = normalizedContactName(raw)
        if (trimmed.isBlank()) return null
        phone(trimmed)?.let { return PhoneTarget(it, "tel:$it", trimmed) }
        val prefs = context.getSharedPreferences("quick_contacts", Context.MODE_PRIVATE)
        val captured = QuickContactStore.snapshot(prefs, trimmed)
        val quick = captured.keys.entries.toList()
        if (quick.size == 1) {
            val number = phone(quick.single().value as? String ?: return null) ?: return null
            return PhoneTarget(number, "quick:${quick.single().key}:$number", trimmed, captured.revision)
        }
        if (quick.isNotEmpty()) return null
        if (!allowAlias && trimmed.all { it.isDigit() || it in " -+()" }) return null
        parseQuickIndex(trimmed)?.let { index ->
            val sortedQuick = prefs.all.entries
                .filter { it.value is String }
                .sortedBy { it.key }
            if (index in 1..sortedQuick.size) {
                val entry = sortedQuick[index - 1]
                val number = phone(entry.value as String) ?: return null
                val indexedSnapshot = QuickContactStore.snapshot(prefs, entry.key)
                return PhoneTarget(number, "quick:${entry.key}:$number", "${entry.key} (#$index)", indexedSnapshot.revision)
            }
        }
        val legacy = QuickContactStore.snapshot(context.getSharedPreferences("voice_contacts", Context.MODE_PRIVATE), trimmed)
        if (legacy.keys.isNotEmpty()) {
            val entry = legacy.keys.entries.singleOrNull() ?: return null
            val number = phone(entry.value as? String ?: return null) ?: return null
            return PhoneTarget(number, "legacy:${entry.key}:$number", trimmed, legacy.revision)
        }
        val matches = mutableListOf<PhoneTarget>()
        if (permission(context, Manifest.permission.READ_CONTACTS)) {
            val displayNameCol = ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(ContactsContract.CommonDataKinds.Phone.CONTACT_ID, displayNameCol, ContactsContract.CommonDataKinds.Phone.NUMBER),
                null, null, null
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val displayName = cursor.getString(1)?.trim() ?: continue
                    val normalized = normalizedContactName(displayName)
                    if (!normalized.equals(trimmed, ignoreCase = true)) continue
                    val number = phone(cursor.getString(2) ?: continue) ?: continue
                    matches += PhoneTarget(number, "contact:${cursor.getLong(0)}:$number", displayName)
                }
            }
        }
        if (matches.isNotEmpty()) {
            val distinctNumbers = matches.map { it.number }.distinct()
            if (distinctNumbers.size == 1) return matches.first()
            return null
        }
        // A learned alias is a resolution hint, never an execution approval. It must still
        // resolve uniquely, appear in the preview and resolve identically at execution.
        if (allowAlias) {
            val alias = com.example.voicebrainlive.memory.BehaviorMemory.getRememberedCallAlias(context, trimmed)
            if (alias != null && !alias.equals(trimmed, ignoreCase = true)) {
                return resolvePhone(context, alias, false)?.let { it.copy(label = "$trimmed → ${it.label}") }
            }
        }
        return null
    }

    private fun permission(context: Context, name: String) =
        ContextCompat.checkSelfPermission(context, name) == PackageManager.PERMISSION_GRANTED

    suspend fun prepare(context: Context, command: String, target: String?, value: String?): SensitiveActionGuard.Operation? =
        prepare(context, command, target, value, true)

    internal suspend fun prepare(context: Context, command: String, target: String?, value: String?, allowAlias:Boolean): SensitiveActionGuard.Operation? {
        val canonical = CommandSafetyPolicy.canonical(command)
        val recipient = target?.takeIf { it.isNotBlank() }
        val content = value // exact UTF-16 string: do not trim, case-fold or normalize
        when (canonical) {
            "make_call", "send_sms" -> {
                val raw = recipient ?: return null
                val resolved = resolvePhone(context, raw, allowAlias) ?: return null
                if (canonical == "send_sms" && content.isNullOrBlank()) return null
                val required = if (canonical == "send_sms") Manifest.permission.SEND_SMS else Manifest.permission.CALL_PHONE
                val simulation = canonical == "make_call" && SettingsActivity.isTestCallMode(context)
                val snapshot = ActionSnapshot(canonical, resolved.label, if (canonical == "send_sms") "Android SMS" else "Android Phone",
                    resolved.id, content, if (canonical == "send_sms") "Send this exact message to ${resolved.number}" else if(simulation) "SIMULATION only; do not place a call to ${resolved.number}" else "Call ${resolved.number}")
                return SensitiveActionGuard.Operation(snapshot,
                    { permission(context, required) && resolvePhone(context, raw, allowAlias) == resolved &&
                        (canonical != "make_call" || SettingsActivity.isTestCallMode(context) == simulation) }, {
                        coroutineContext.ensureActive()
                        if(canonical == "make_call" && SettingsActivity.isTestCallMode(context) != simulation)
                            return@Operation "BLOCKED: Call simulation mode changed; new approval required."
                        if (!permission(context, required)) "BLOCKED: Android permission revoked."
                        else if(simulation) "SIMULATED_CALL: စမ်းသပ်မှုသာဖြစ်၍ ဖုန်းတကယ်မခေါ်ပါ။"
                        else try {
                            if (canonical == "send_sms") {
                                if (ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED)
                                    return@Operation "BLOCKED: SMS permission revoked."
                                val sms = SmsManager.getDefault()
                                val parts = sms.divideMessage(content!!)
                                if (parts.size == 1) sms.sendTextMessage(resolved.number, null, content, null, null)
                                else sms.sendMultipartTextMessage(resolved.number, null, parts, null, null)
                                "SMS request submitted; delivery unverified."
                            } else {
                                if (ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED)
                                    return@Operation "BLOCKED: Phone permission revoked."
                                if(SettingsActivity.isTestCallMode(context) != simulation)
                                    return@Operation "BLOCKED: Call simulation mode changed; new approval required."
                                context.startActivity(Intent(Intent.ACTION_CALL, Uri.parse("tel:${resolved.number}"))
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                "Call requested."
                            }
                        } catch (_: SecurityException) { "BLOCKED: Android permission denied." }
                        catch (_: Exception) { "FAILED/OUTCOME_UNKNOWN: No automatic retry." }
                    })
            }
            "send_messenger", "send_whatsapp" -> {
                val raw = recipient ?: return null
                if (content.isNullOrBlank()) return null
                val app = if (canonical == "send_whatsapp") "com.whatsapp" else "com.facebook.orca"
                // Third-party reply PendingIntents can change destination. Open a package-bound draft only.
                fun draft() = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    setPackage(app)
                    putExtra(Intent.EXTRA_TEXT, content)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                fun available() = draft().resolveActivity(context.packageManager)?.packageName == app
                if (!available()) return null
                val snapshot = ActionSnapshot(canonical, raw, app, "draft:$app", content,
                    "စာကြမ်းဖွင့်မယ်။ App ထဲမှာ လက်ခံသူကို ကိုယ်တိုင်ရွေးပြီး ပို့ပါ။")
                return SensitiveActionGuard.Operation(snapshot, { available() }, {
                    coroutineContext.ensureActive()
                    if (!available()) return@Operation "BLOCKED: Message app unavailable."
                    try {
                        context.startActivity(draft())
                        "စာကြမ်းဖွင့်ထားပါတယ်။ လက်ခံသူကို စစ်ပြီး app ထဲမှာ ပို့ပါ။"
                    } catch (_: Exception) { "FAILED: စာကြမ်းဖွင့်မရပါ။" }
                })
            }
            "send_email" -> {
                val email = recipient?.takeIf { android.util.Patterns.EMAIL_ADDRESS.matcher(it).matches() } ?: return null
                if (content.isNullOrBlank()) return null
                return SensitiveActionGuard.Operation(ActionSnapshot(canonical, email, "Gmail draft", "mailto:$email", content,
                    "Open a draft with exact body; Gmail Send still requires user interaction"), { true }, {
                    context.startActivity(Intent(Intent.ACTION_SENDTO, Uri.fromParts("mailto", email, null))
                        .setPackage("com.google.android.gm").putExtra(Intent.EXTRA_TEXT, content)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    "Email draft opened; not sent."
                })
            }
            "delete_note", "clear_notes" -> {
                val dao = VoiceBrainDatabase.getInstance(context).noteDao()
                val all = dao.getAllNotes() // no legacy-import/memory migration as an authorization side effect
                val selected = if (canonical == "clear_notes") all else {
                    val raw = recipient ?: return null
                    val id = raw.removePrefix("id:").toLongOrNull()
                    all.filter { if (id != null) it.id == id else it.title == raw }.takeIf { it.size == 1 } ?: return null
                }
                if (selected.isEmpty()) return null
                val snapshot = ActionSnapshot(canonical, "Local notes", "VoiceBrainLive Room notes", selected.joinToString(",") { it.id.toString() },
                    selected.joinToString("\n\n") { "ID ${it.id}: ${it.title}\n${it.content}" },
                    "Delete ONLY these ${selected.size} note IDs; no conversations/reminders", selected.toString())
                return SensitiveActionGuard.Operation(snapshot,
                    { val now = dao.getAllNotes(); selected.all { it in now } }, {
                        var deleted = 0
                        selected.forEach { note ->
                            coroutineContext.ensureActive()
                            deleted += dao.deleteApprovedSnapshot(note.id, note.title, note.content, note.timestamp)
                        }
                        if (deleted == selected.size) "Deleted $deleted approved notes."
                        else "PARTIAL/BLOCKED: $deleted approved notes deleted; changed items were retained."
                    })
            }
            "delete_contact", "edit_contact", "update_contact", "add_contact" -> {
                val raw = recipient ?: return null
                val prefs = context.getSharedPreferences("quick_contacts", Context.MODE_PRIVATE)
                val captured = QuickContactStore.snapshot(prefs, raw)
                val original = captured.keys
                val keys = original.keys.toList()
                val key = if (canonical == "add_contact") raw.lowercase(java.util.Locale.ROOT) else keys.singleOrNull() ?: return null
                val old = original[key] as? String
                if (canonical != "add_contact" && old == null) return null
                if (canonical == "add_contact" && (old != null || keys.isNotEmpty())) return null
                val number = if (canonical == "delete_contact") null else phone(content ?: return null) ?: return null
                val snapshot = ActionSnapshot(canonical, raw, "VoiceBrainLive quick contacts", "quick:$key", content,
                    "${if (canonical == "delete_contact") "Delete" else "Write number '$number' to"} only quick-contact key '$key'; old number: ${old ?: "none"}", old.orEmpty())
                return SensitiveActionGuard.Operation(snapshot, { QuickContactStore.current(prefs, captured) }, {
                    coroutineContext.ensureActive()
                    if (QuickContactStore.compareAndWrite(prefs, captured) {
                        if (canonical == "delete_contact") remove(key) else putString(key, number)
                    }) "Approved quick contact updated."
                    else "BLOCKED: Contact changed or write failed; new approval required."
                })
            }
            "send_to_notion" -> {
                val db = SettingsActivity.getNotionDatabaseId(context)?.takeIf { it.isNotBlank() } ?: return null
                val title = recipient ?: return null
                val body = content?.takeIf { it.isNotBlank() } ?: return null
                val client = NotionClient(context)
                val prepared = client.prepareExactCreate(title, body) ?: return null
                return SensitiveActionGuard.Operation(ActionSnapshot(canonical, title, "Notion database", prepared.databaseId, body,
                    "Create one page: exact title '$title', Category=Quick Note, Status=မလုပ်ရသေး; exact body in Content and one paragraph"),
                    { SettingsActivity.getNotionDatabaseId(context) == db && prepared.isCurrent() }, {
                        if (prepared.submit()) "Notion page creation reported success."
                        else "FAILED/OUTCOME_UNKNOWN: One Notion POST failed; no schema fallback or automatic retry."
                    })
            }
            "click_at" -> {
                val raw = recipient ?: content ?: return null
                val (x, y) = ScreenElementMatcher.parsePointCoordinates(raw) ?: return null
                val service = VoiceBrainAccessibilityService.instance ?: return null
                val targetId = "coord:${x.toInt()},${y.toInt()}"
                val snapshot = ActionSnapshot(
                    canonical,
                    targetId,
                    "Accessibility UI",
                    targetId,
                    null,
                    "Tap screen at coordinates (${x.toInt()}, ${y.toInt()})"
                )
                return SensitiveActionGuard.Operation(
                    snapshot,
                    { VoiceBrainAccessibilityService.instance === service },
                    {
                        withContext(Dispatchers.Main) {
                            coroutineContext.ensureActive()
                            if (VoiceBrainAccessibilityService.instance !== service) {
                                "BLOCKED: Accessibility service changed or disconnected."
                            } else if (service.clickAt(x, y)) {
                                "Screen clicked at ${x.toInt()}, ${y.toInt()}"
                            } else {
                                "Failed to click at ${x.toInt()}, ${y.toInt()}"
                            }
                        }
                    }
                )
            }
            "swipe_gesture" -> {
                val raw = recipient ?: content ?: return null
                val coords = ScreenElementMatcher.parseSwipeCoordinates(raw) ?: return null
                val service = VoiceBrainAccessibilityService.instance ?: return null
                val (sx, sy, ex, ey) = listOf(coords[0], coords[1], coords[2], coords[3])
                val targetId = "swipe:${sx.toInt()},${sy.toInt()}->${ex.toInt()},${ey.toInt()}"
                val snapshot = ActionSnapshot(
                    canonical,
                    targetId,
                    "Accessibility UI",
                    targetId,
                    null,
                    "Swipe from (${sx.toInt()}, ${sy.toInt()}) to (${ex.toInt()}, ${ey.toInt()})"
                )
                return SensitiveActionGuard.Operation(
                    snapshot,
                    { VoiceBrainAccessibilityService.instance === service },
                    {
                        withContext(Dispatchers.Main) {
                            coroutineContext.ensureActive()
                            if (VoiceBrainAccessibilityService.instance !== service) {
                                "BLOCKED: Accessibility service changed or disconnected."
                            } else if (service.swipe(sx, sy, ex, ey)) {
                                "Swiped from ${sx.toInt()},${sy.toInt()} to ${ex.toInt()},${ey.toInt()}"
                            } else {
                                "Failed to perform swipe"
                            }
                        }
                    }
                )
            }
            "click_text", "long_click" -> {
                val raw = recipient ?: content?.takeIf { it.isNotBlank() } ?: return null
                val service = VoiceBrainAccessibilityService.instance ?: return null
                val element = service.resolveElement(raw) ?: return null
                if (element.bounds.width() <= 0 || element.bounds.height() <= 0) return null
                val label = element.text.ifBlank { element.contentDesc ?: raw }
                val targetId = "ui:#${element.index}:${element.bounds.left},${element.bounds.top},${element.bounds.right},${element.bounds.bottom}"
                val actionVerb = if (canonical == "long_click") "Long press" else "Tap"
                val snapshot = ActionSnapshot(
                    canonical,
                    label,
                    "Accessibility UI",
                    targetId,
                    null,
                    "$actionVerb element #${element.index} \"$label\" at (${element.bounds.centerX()}, ${element.bounds.centerY()})"
                )
                val capturedBounds = android.graphics.Rect(element.bounds)
                return SensitiveActionGuard.Operation(
                    snapshot,
                    {
                        val currentService = VoiceBrainAccessibilityService.instance ?: return@Operation false
                        if (currentService !== service) return@Operation false
                        val nowEl = currentService.resolveElement("#${element.index}")
                            ?: currentService.resolveElement(raw)
                        nowEl != null && nowEl.bounds == capturedBounds && nowEl.text == element.text &&
                            nowEl.contentDesc == element.contentDesc
                    },
                    {
                        withContext(Dispatchers.Main) {
                            coroutineContext.ensureActive()
                            if (VoiceBrainAccessibilityService.instance !== service) {
                                return@withContext "BLOCKED: Accessibility service changed or disconnected."
                            }
                            val current = service.resolveElement("#${element.index}")
                            if (current == null || current.bounds != capturedBounds || current.text != element.text ||
                                current.contentDesc != element.contentDesc)
                                return@withContext "BLOCKED: Screen target changed."
                            val ok = if (canonical == "long_click") {
                                service.longClickText("#${element.index}")
                            } else {
                                service.clickText("#${element.index}")
                            }
                            if (ok) {
                                if (canonical == "long_click") "စခရင်ပေါ်ရှိ \"$label\" ကို ဖိနှိပ် (Long Press) လိုက်ပါပြီ။"
                                else "စခရင်ပေါ်ရှိ \"$label\" ကို နှိပ်လိုက်ပါပြီ။"
                            } else {
                                "စခရင်ပေါ်တွင် \"$label\" ကို လုပ်ဆောင်ရန် မအောင်မြင်ပါ။"
                            }
                        }
                    }
                )
            }
            "double_click" -> {
                val raw = recipient ?: content?.takeIf { it.isNotBlank() } ?: return null
                val service = VoiceBrainAccessibilityService.instance ?: return null
                val coords = ScreenElementMatcher.parsePointCoordinates(raw)
                if (coords != null) {
                    val (x, y) = coords
                    val targetId = "coord:${x.toInt()},${y.toInt()}"
                    val snapshot = ActionSnapshot(
                        canonical,
                        targetId,
                        "Accessibility UI",
                        targetId,
                        null,
                        "Double tap screen at coordinates (${x.toInt()}, ${y.toInt()})"
                    )
                    return SensitiveActionGuard.Operation(
                        snapshot,
                        { VoiceBrainAccessibilityService.instance === service },
                        {
                            withContext(Dispatchers.Main) {
                                coroutineContext.ensureActive()
                                if (VoiceBrainAccessibilityService.instance !== service) {
                                    "BLOCKED: Accessibility service changed or disconnected."
                                } else if (service.doubleClickAt(x, y)) {
                                    "Double clicked at ${x.toInt()}, ${y.toInt()}"
                                } else {
                                    "Failed to double click"
                                }
                            }
                        }
                    )
                }
                val element = service.resolveElement(raw) ?: return null
                if (element.bounds.width() <= 0 || element.bounds.height() <= 0) return null
                val label = element.text.ifBlank { element.contentDesc ?: raw }
                val capturedBounds = android.graphics.Rect(element.bounds)
                val targetId = "ui:#${element.index}:${element.bounds.left},${element.bounds.top},${element.bounds.right},${element.bounds.bottom}"
                val snapshot = ActionSnapshot(
                    canonical,
                    label,
                    "Accessibility UI",
                    targetId,
                    null,
                    "Double tap element #${element.index} \"$label\" at (${element.bounds.centerX()}, ${element.bounds.centerY()})"
                )
                return SensitiveActionGuard.Operation(
                    snapshot,
                    {
                        val currentService = VoiceBrainAccessibilityService.instance ?: return@Operation false
                        if (currentService !== service) return@Operation false
                        val nowEl = currentService.resolveElement("#${element.index}")
                            ?: currentService.resolveElement(raw)
                        nowEl != null && nowEl.bounds == capturedBounds
                    },
                    {
                        withContext(Dispatchers.Main) {
                            coroutineContext.ensureActive()
                            if (VoiceBrainAccessibilityService.instance !== service) {
                                return@withContext "BLOCKED: Accessibility service changed or disconnected."
                            }
                            val firstOk = service.clickText("#${element.index}")
                            if (!firstOk) {
                                return@withContext "စခရင်ပေါ်တွင် \"$label\" ကို ရှာမတွေ့သဖြင့် နှစ်ချက်နှိပ်ရန် မအောင်မြင်ပါ။"
                            }
                            delay(120L)
                            val secondOk = service.clickText("#${element.index}")
                            if (secondOk) "\"$label\" ကို နှစ်ချက် နှိပ်လိုက်ပါပြီ။"
                            else "\"$label\" ကို ပထမတစ်ချက်သာ နှိပ်နိုင်ခဲ့ပြီး ဒုတိယတစ်ချက် မအောင်မြင်ပါ။"
                        }
                    }
                )
            }
            "input_text" -> {
                val text = content ?: return null
                if (text.isBlank()) return null
                val service = VoiceBrainAccessibilityService.instance ?: return null
                val targetField = recipient
                if (targetField != null) {
                    val resolved = service.resolveElement(targetField) ?: return null
                    if (!resolved.isEditable) return null
                } else if (!service.hasEditableField()) {
                    return null
                }
                val label = targetField ?: "Focused input field"
                val snapshot = ActionSnapshot(
                    canonical,
                    label,
                    "Accessibility UI",
                    "input:$label",
                    text,
                    "Enter exact text into \"$label\""
                )
                return SensitiveActionGuard.Operation(
                    snapshot,
                    { VoiceBrainAccessibilityService.instance === service && service.hasEditableField() },
                    {
                        withContext(Dispatchers.Main) {
                            coroutineContext.ensureActive()
                            if (VoiceBrainAccessibilityService.instance !== service) {
                                "BLOCKED: Accessibility service changed or disconnected."
                            } else if (service.inputText(text, targetField)) {
                                "\"$text\" ကို ရိုက်ထည့်လိုက်ပါပြီ။"
                            } else {
                                "စာရိုက်ရန် နေရာ မတွေ့ပါ။"
                            }
                        }
                    }
                )
            }
            "clear_text" -> {
                val service = VoiceBrainAccessibilityService.instance ?: return null
                if (!service.hasEditableField()) return null
                val snapshot = ActionSnapshot(
                    canonical,
                    "Focused input field",
                    "Accessibility UI",
                    "clear:focused",
                    null,
                    "Clear text in the currently focused/editable field"
                )
                return SensitiveActionGuard.Operation(
                    snapshot,
                    { VoiceBrainAccessibilityService.instance === service && service.hasEditableField() },
                    {
                        withContext(Dispatchers.Main) {
                            coroutineContext.ensureActive()
                            if (VoiceBrainAccessibilityService.instance !== service) {
                                "BLOCKED: Accessibility service changed or disconnected."
                            } else if (service.clearText()) {
                                "စာသားများကို ရှင်းလင်းလိုက်ပါပြီ။"
                            } else {
                                "ရှင်းလင်းစရာ နေရာ မတွေ့ပါ။"
                            }
                        }
                    }
                )
            }
            "scroll_screen" -> {
                val dir = (recipient ?: content ?: "down").trim().lowercase(java.util.Locale.ROOT)
                if (dir !in ScreenElementMatcher.VALID_SCROLL_DIRECTIONS) return null
                val service = VoiceBrainAccessibilityService.instance ?: return null
                val snapshot = ActionSnapshot(
                    canonical,
                    dir,
                    "Accessibility UI",
                    "scroll:$dir",
                    null,
                    "Scroll active screen $dir"
                )
                return SensitiveActionGuard.Operation(
                    snapshot,
                    { VoiceBrainAccessibilityService.instance === service },
                    {
                        withContext(Dispatchers.Main) {
                            coroutineContext.ensureActive()
                            if (VoiceBrainAccessibilityService.instance !== service) {
                                "BLOCKED: Accessibility service changed or disconnected."
                            } else if (service.scroll(dir)) {
                                "စခရင်ကို $dir ရွှေ့လိုက်ပါပြီ။"
                            } else {
                                "ရွှေ့စရာ စခရင် မတွေ့ပါ။"
                            }
                        }
                    }
                )
            }
            "perform_system_action" -> {
                val action = (recipient ?: content)?.trim()?.lowercase(java.util.Locale.ROOT) ?: return null
                if (action !in ScreenElementMatcher.VALID_SYSTEM_ACTIONS) return null
                val service = VoiceBrainAccessibilityService.instance ?: return null
                val snapshot = ActionSnapshot(
                    canonical,
                    action,
                    "Accessibility System Action",
                    "system:$action",
                    null,
                    "Perform system navigation/action: $action"
                )
                return SensitiveActionGuard.Operation(
                    snapshot,
                    { VoiceBrainAccessibilityService.instance === service },
                    {
                        withContext(Dispatchers.Main) {
                            coroutineContext.ensureActive()
                            if (VoiceBrainAccessibilityService.instance !== service) {
                                "BLOCKED: Accessibility service changed or disconnected."
                            } else if (service.performSystem(action)) {
                                "$action လုပ်ဆောင်လိုက်ပါပြီ။"
                            } else {
                                "$action လုပ်ဆောင်ရန် မအောင်မြင်ပါ။"
                            }
                        }
                    }
                )
            }
            // Calendar defaults, broad memory resets, last-note sharing, and title-based
            // remote mutations cannot yet supply a stable immutable target.
            // They remain blocked, never unlocked by yes/biometrics/automation configuration alone.
            else -> return null
        }
    }
}
