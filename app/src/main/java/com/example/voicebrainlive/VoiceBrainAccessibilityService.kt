package com.example.voicebrainlive

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pure Kotlin matching, normalization, synonym expansion, and scoring helpers.
 * Kept free of Android framework dependencies so JVM unit tests can verify behavior directly.
 */
internal object ScreenElementMatcher {

    private val ZERO_WIDTH_REGEX = Regex("""[\u200B-\u200D\uFEFF]""")
    // Preserve Unicode letters, combining marks (essential for Burmese vowel/medial/tone signs),
    // digits, whitespace, and Myanmar + Myanmar Extended-A (\uAA60-\uAA7F) / Extended-B (\uA9E0-\uA9FF).
    private val NON_CONTENT_REGEX = Regex("""[^\p{L}\p{M}\p{N}\s\u1000-\u109F\uAA60-\uAA7F\uA9E0-\uA9FF]""")
    private val MULTI_SPACE_REGEX = Regex("""\s+""")
    private val INDEX_PATTERN = Regex("""^(?:#|နံပါတ်\s*|element\s*|အမှတ်\s*)?([၀-၉0-9]+)$""", RegexOption.IGNORE_CASE)

    val SYNONYMS: Map<String, List<String>> = mapOf(
        "next" to listOf("next", "continue", "confirm", "done", "ok", "submit", "agree", "next step", "forward", "နောက်တစ်ဆင့်", "နောက်တဆင့်", "ရှေ့ဆက်", "ရှေ့တိုး", "လုပ်ဆောင်မည်", "သဘောတူသည်", "အိုကေ", "နက်စ်"),
        "back" to listOf("back", "previous", "go back", "return", "နောက်သို့", "နောက်ဆုတ်", "အနောက်သို့", "ပြန်သွား", "ဘတ်", "arrow_back", "ic_back"),
        "ok" to listOf("ok", "okay", "confirm", "done", "yes", "agree", "accept", "အိုကေ", "လုပ်မယ်", "ဟုတ်ကဲ့", "သဘောတူတယ်", "အတည်ပြု"),
        "cancel" to listOf("cancel", "close", "dismiss", "exit", "stop", "ပယ်ဖျက်", "ဖျက်သိမ်း", "ပိတ်ပါ", "မလုပ်တော့ပါ", "ကြက်ခြေခတ်", "x", "close_button"),
        "delete" to listOf("delete", "remove", "clear", "trash", "bin", "ဖျက်ပါ", "ဖျက်", "ပယ်ဖျက်ပါ", "အမှိုက်ပုံး"),
        "search" to listOf("search", "find", "query", "lookup", "explore", "ရှာပါ", "ရှာပေး", "ရှာမည်", "မှန်ဘီလူး", "search_button", "ic_search"),
        "send" to listOf("send", "submit", "post", "share", "ပို့မည်", "ပေးပို့ပါ", "စာပို့", "တင်မည်", "send_button", "ic_send"),
        "save" to listOf("save", "keep", "store", "done", "သိမ်းပါ", "သိမ်းဆည်း", "မှတ်ပါ", "ပြီးပါပြီ"),
        "edit" to listOf("edit", "modify", "change", "pencil", "ပြင်ပါ", "ပြင်ဆင်", "ရေးမည်"),
        "play" to listOf("play", "start", "resume", "ဖွင့်ပါ", "စတင်ပါ", "play_arrow"),
        "pause" to listOf("pause", "stop", "ခေတ္တရပ်", "ရပ်ပါ", "ခေတ္တပိတ်"),
        "home" to listOf("home", "main", "မူလမျက်နှာပြင်", "ပင်မမျက်နှာပြင်", "home_page"),
        "menu" to listOf("menu", "more", "options", "overflow", "နောက်ထပ်", "မီနူး", "more_vert", "drawer"),
        "settings" to listOf("settings", "preferences", "gear", "config", "ပြင်ဆင်ချက်များ", "ဆက်တင်", "အပြင်အဆင်"),
        "camera" to listOf("camera", "photo", "capture", "ကင်မရာ", "ဓာတ်ပုံ"),
        "mic" to listOf("mic", "microphone", "voice", "record", "မိုက်", "အသံဖမ်း"),
        "like" to listOf("like", "thumb", "favorite", "love", "ကြိုက်တယ်", "သဘောကျ"),
        "share" to listOf("share", "forward", "မျှဝေပါ", "ရှယ်မည်"),
        "download" to listOf("download", "save offline", "install", "ဒေါင်းလုဒ်", "ရယူပါ"),
        "cart" to listOf("cart", "basket", "bag", "shop", "ဈေးခြင်း", "လှည်း", "ဝယ်မည်"),
        "call" to listOf("call", "phone", "dial", "ဖုန်းခေါ်", "ဖုန်းဆက်")
    )

    // Bidirectional synonym index: English -> Burmese AND Burmese -> English.
    private val REVERSE_SYNONYM_INDEX: Map<String, Set<String>> by lazy {
        val map = mutableMapOf<String, MutableSet<String>>()
        for ((canonical, terms) in SYNONYMS) {
            val normalizedGroup = buildSet {
                val c = normalizeString(canonical)
                if (c.isNotBlank()) add(c)
                for (t in terms) {
                    val nt = normalizeString(t)
                    if (nt.isNotBlank()) add(nt)
                }
            }
            for (term in normalizedGroup) {
                map.getOrPut(term) { linkedSetOf() }.addAll(normalizedGroup)
            }
        }
        map
    }

    val VALID_SCROLL_DIRECTIONS: Set<String> = setOf(
        "up", "down", "left", "right", "top", "bottom", "forward", "backward"
    )

    val VALID_SYSTEM_ACTIONS: Set<String> = setOf(
        "back", "နောက်ဆုတ်", "အနောက်သို့",
        "home", "မူလမျက်နှာပြင်",
        "recents", "recent_apps", "လတ်တလောသုံးအက်ပ်များ", "ရှေ့တိုး",
        "notifications", "နိုတီ", "အသိပေးချက်များ",
        "quick_settings", "အမြန်ဆက်တင်များ",
        "power_dialog", "ပါဝါ",
        "split_screen", "စခရင်နှစ်ခြမ်းခွဲ",
        "lock_screen", "စခရင်ပိတ်",
        "take_screenshot", "screenshot", "စခရင်ရှော့",
        "dismiss_notifications"
    )

    data class MatchCandidate(
        val index: Int,
        val text: String,
        val contentDesc: String?,
        val hintText: String? = null,
        val resourceId: String?,
        val isClickable: Boolean,
        val isEditable: Boolean,
        val isEnabled: Boolean = true,
        val isVisible: Boolean = true
    )

    fun normalizeString(input: String): String {
        return input.lowercase(Locale.ROOT)
            .replace(ZERO_WIDTH_REGEX, "")
            .replace(NON_CONTENT_REGEX, " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
    }

    fun burmeseDigitsToAscii(input: String): String =
        input.map { ch ->
            if (ch in '၀'..'၉') ('0'.code + ch.code - '၀'.code).toChar() else ch
        }.joinToString("")

    fun parseElementIndex(target: String): Int? {
        val match = INDEX_PATTERN.find(target.trim()) ?: return null
        return burmeseDigitsToAscii(match.groupValues[1]).toIntOrNull()?.takeIf { it > 0 }
    }

    fun parsePointCoordinates(raw: String?): Pair<Float, Float>? {
        val parts = raw?.split(",") ?: return null
        if (parts.size != 2) return null
        val x = parts[0].trim().toFloatOrNull() ?: return null
        val y = parts[1].trim().toFloatOrNull() ?: return null
        if (!x.isFinite() || !y.isFinite() || x < 0f || y < 0f) return null
        return x to y
    }

    fun parseSwipeCoordinates(raw: String?): FloatArray? {
        val parts = raw?.split(",") ?: return null
        if (parts.size != 4) return null
        val coords = FloatArray(4) { i ->
            val v = parts[i].trim().toFloatOrNull() ?: return null
            if (!v.isFinite() || v < 0f) return null
            v
        }
        return coords
    }

    /**
     * Bidirectional synonym lookup (English->Burmese and Burmese->English).
     * Excludes the query itself from the returned alternatives.
     */
    fun getSynonymsFor(query: String): List<String> {
        val norm = normalizeString(query)
        if (norm.isBlank()) return emptyList()
        val group = REVERSE_SYNONYM_INDEX[norm] ?: return emptyList()
        return group.filter { it != norm }
    }

    /**
     * Scores a single normalized label against a normalized query.
     * Higher score = stronger match; 0 = no match.
     *
     * Priority: exact (1000) > startsWith (750) > whole-token match (600/450) > contains (250)
     * Single-character noise labels/queries are ignored for substring matching.
     */
    fun scoreLabel(
        rawQuery: String,
        normQuery: String,
        rawLabel: String?,
        normLabel: String,
        isResourceId: Boolean = false
    ): Int {
        if (rawLabel.isNullOrBlank() && normLabel.isBlank()) return 0
        val trimmedRawLabel = rawLabel?.trim().orEmpty()
        val trimmedRawQuery = rawQuery.trim()
        val basePenalty = if (isResourceId) 150 else 0

        if (trimmedRawQuery.isNotEmpty() && trimmedRawLabel.equals(trimmedRawQuery, ignoreCase = true)) {
            return (1000 - basePenalty).coerceAtLeast(1)
        }
        if (normQuery.isNotBlank() && normLabel == normQuery) {
            return (950 - basePenalty).coerceAtLeast(1)
        }
        if (normQuery.length < 2 || normLabel.length < 2) {
            return 0
        }
        if (normLabel.startsWith(normQuery)) {
            return (750 - basePenalty).coerceAtLeast(1)
        }

        val queryTokens = normQuery.split(' ').filter { it.isNotEmpty() }
        val labelTokens = normLabel.split(' ').filter { it.isNotEmpty() }
        if (queryTokens.isNotEmpty() && labelTokens.isNotEmpty()) {
            val matchedTokens = queryTokens.count { qt -> labelTokens.contains(qt) }
            if (matchedTokens == queryTokens.size) {
                return (600 - basePenalty).coerceAtLeast(1)
            }
            if (matchedTokens > 0) {
                val ratio = (matchedTokens * 100) / queryTokens.size
                if (ratio >= 50) {
                    return (400 + ratio - basePenalty).coerceAtLeast(1)
                }
            }
        }

        if (normLabel.contains(normQuery)) {
            val brevityBonus = ((normQuery.length * 40) / normLabel.length).coerceIn(0, 40)
            return (250 + brevityBonus - basePenalty).coerceAtLeast(1)
        }

        // Guard reverse containment so tiny labels (e.g. "x", "a") never hijack a longer query.
        if (normLabel.length >= 3 && normQuery.contains(normLabel)) {
            val coverageBonus = ((normLabel.length * 40) / normQuery.length).coerceIn(0, 40)
            return (160 + coverageBonus - basePenalty).coerceAtLeast(1)
        }

        return 0
    }

    fun scoreCandidate(
        candidate: MatchCandidate,
        rawQuery: String,
        normQuery: String,
        preferEditable: Boolean = false
    ): Int {
        val normText = normalizeString(candidate.text)
        val normDesc = normalizeString(candidate.contentDesc.orEmpty())
        val normHint = normalizeString(candidate.hintText.orEmpty())
        val normResId = normalizeString(candidate.resourceId.orEmpty())

        val bestLabelScore = maxOf(
            scoreLabel(rawQuery, normQuery, candidate.text, normText),
            scoreLabel(rawQuery, normQuery, candidate.contentDesc, normDesc),
            scoreLabel(rawQuery, normQuery, candidate.hintText, normHint),
            scoreLabel(rawQuery, normQuery, candidate.resourceId, normResId, isResourceId = true)
        )
        if (bestLabelScore <= 0) return 0

        var bonus = 0
        if (candidate.isClickable) bonus += 40
        if (candidate.isEnabled) bonus += 25
        if (candidate.isVisible) bonus += 20
        if (preferEditable && candidate.isEditable) bonus += 50
        return bestLabelScore + bonus
    }

    /**
     * Returns the index into [candidates] of the best scored match, or -1 if none matched.
     */
    fun findBestCandidateIndex(
        candidates: List<MatchCandidate>,
        rawQuery: String,
        preferEditable: Boolean = false
    ): Int {
        if (candidates.isEmpty() || rawQuery.isBlank()) return -1
        val normQuery = normalizeString(rawQuery)
        var bestIdx = -1
        var bestScore = 0
        var bestLen = Int.MAX_VALUE
        var bestClickable = false

        for (i in candidates.indices) {
            val c = candidates[i]
            if (!c.isVisible) continue
            val s = scoreCandidate(c, rawQuery, normQuery, preferEditable)
            if (s <= 0) continue
            val labelLen = (c.text.ifBlank { c.contentDesc.orEmpty() }).length.let { if (it == 0) Int.MAX_VALUE else it }
            val isBetter = when {
                s > bestScore -> true
                s == bestScore && c.isClickable && !bestClickable -> true
                s == bestScore && c.isClickable == bestClickable && labelLen < bestLen -> true
                else -> false
            }
            if (isBetter) {
                bestScore = s
                bestIdx = i
                bestLen = labelLen
                bestClickable = c.isClickable
            }
        }
        return bestIdx
    }
}

/**
2.2/3.0 Feature: Accessibility-based UI Automation (Voice Access)
Allows VoiceBrain to click, scroll, type, and navigate on screen.
*/
class VoiceBrainAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "VoiceBrainAccess"
        const val MAX_DUMP_NODES = 300
        const val MAX_DUMP_DEPTH = 30
        private const val COMMAND_STABILITY_WINDOW_MS = 1500L
        private const val MAX_PROPAGATED_LABELS = 4
        private const val MAX_PROPAGATED_LENGTH = 120

        @Volatile
        var instance: VoiceBrainAccessibilityService? = null
            private set
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        Log.i(TAG, "VoiceBrainAccessibilityService Connected")
        instance = this
    }

    override fun onDestroy() {
        pendingScreenRefresh?.let(screenRefreshHandler::removeCallbacks)
        pendingScreenRefresh = null
        Log.i(TAG, "VoiceBrainAccessibilityService Destroyed")
        if (instance == this) {
            instance = null
        }
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Keep a short-lived live snapshot so Observe -> Reason -> Act sees UI changes.
        if (event == null) return
        val eventType = event.eventType
        when (eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            AccessibilityEvent.TYPE_VIEW_SCROLLED,
            AccessibilityEvent.TYPE_VIEW_CLICKED -> {
                pendingScreenRefresh?.let(screenRefreshHandler::removeCallbacks)
                pendingScreenRefresh = Runnable {
                    pendingScreenRefresh = null
                    val isContentOnly = eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
                    if (isContentOnly && System.currentTimeMillis() < commandPinUntilMs) {
                        // Do not overwrite cached #index elements while a user/agent command is resolving.
                        return@Runnable
                    }
                    dumpScreenContents(fromBackgroundEvent = true)
                }
                screenRefreshHandler.postDelayed(pendingScreenRefresh!!, 120L)
            }
        }
    }

    override fun onInterrupt() {
        Log.w(TAG, "VoiceBrainAccessibilityService Interrupted")
    }

    data class ScreenElement(
        val index: Int,
        val text: String,
        val contentDesc: String?,
        val resourceId: String?,
        val className: String?,
        val bounds: Rect,
        val isClickable: Boolean,
        val isEditable: Boolean,
        val isEnabled: Boolean = true,
        val isVisibleToUser: Boolean = true,
        val hintText: String? = null
    )

    private val elementsLock = Any()
    private val cachedElements = mutableListOf<ScreenElement>()
    @Volatile private var lastScreenDump: String = ""
    @Volatile private var lastScreenDumpAtMs: Long = 0L
    @Volatile private var commandPinUntilMs: Long = 0L
    private val screenRefreshHandler = Handler(Looper.getMainLooper())
    private var pendingScreenRefresh: Runnable? = null

    private fun pinSnapshotForCommand() {
        commandPinUntilMs = System.currentTimeMillis() + COMMAND_STABILITY_WINDOW_MS
    }

    fun getCachedElementsSnapshot(): List<ScreenElement> = synchronized(elementsLock) {
        cachedElements.toList()
    }

    /** Return the current bounded screen state, refreshing stale cache entries. */
    fun getLiveScreenContents(maxAgeMs: Long = 900L): String {
        val now = System.currentTimeMillis()
        val cached = lastScreenDump
        return if (cached.isNotBlank() && now - lastScreenDumpAtMs <= maxAgeMs) cached else dumpScreenContents()
    }

    private fun getScreenBounds(): Rect {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val wm = getSystemService(WindowManager::class.java)
            if (wm != null) {
                Rect(wm.currentWindowMetrics.bounds)
            } else {
                val dm = resources.displayMetrics
                Rect(0, 0, dm.widthPixels, dm.heightPixels)
            }
        } else {
            val dm = resources.displayMetrics
            Rect(0, 0, dm.widthPixels, dm.heightPixels)
        }
    }

    private fun isValidOnScreenBounds(rect: Rect, screenBounds: Rect = getScreenBounds()): Boolean {
        return rect.width() > 0 && rect.height() > 0 && Rect.intersects(rect, screenBounds)
    }

    /**
     * Collects interactive window roots (dialogs, bottom sheets, system popups, permission prompts)
     * plus rootInActiveWindow, filtering out VoiceBrainLive's own package and accessibility overlays.
     * Callers MUST recycle every returned node.
     */
    private fun collectInteractiveRoots(): List<AccessibilityNodeInfo> {
        val selfPkg = packageName
        val roots = mutableListOf<AccessibilityNodeInfo>()
        val seenWindowIds = mutableSetOf<Int>()

        val windowList = try {
            windows
        } catch (_: Exception) {
            null
        }
        if (!windowList.isNullOrEmpty()) {
            val screenBounds = getScreenBounds()
            val sorted = windowList.sortedByDescending {
                when {
                    it.isFocused -> 3
                    it.isActive -> 2
                    it.type == AccessibilityWindowInfo.TYPE_SYSTEM -> 1
                    else -> 0
                }
            }
            for (window in sorted) {
                if (window.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) continue
                if (window.type != AccessibilityWindowInfo.TYPE_APPLICATION &&
                    window.type != AccessibilityWindowInfo.TYPE_SYSTEM
                ) continue
                val wBounds = Rect()
                window.getBoundsInScreen(wBounds)
                if (!wBounds.isEmpty && !Rect.intersects(wBounds, screenBounds)) continue
                val root = window.root ?: continue
                val rootPkg = root.packageName?.toString()
                if (rootPkg == selfPkg) {
                    root.recycle()
                    continue
                }
                if (seenWindowIds.add(window.id)) {
                    roots.add(root)
                } else {
                    root.recycle()
                }
            }
        }

        val activeRoot = rootInActiveWindow
        if (activeRoot != null) {
            val pkg = activeRoot.packageName?.toString()
            if (pkg != selfPkg && seenWindowIds.add(activeRoot.windowId)) {
                roots.add(0, activeRoot)
            } else {
                activeRoot.recycle()
            }
        }
        return roots
    }

    private fun hasActionClick(node: AccessibilityNodeInfo): Boolean =
        node.actionList?.any { it.id == AccessibilityNodeInfo.ACTION_CLICK } == true

    private fun hasActionLongClick(node: AccessibilityNodeInfo): Boolean =
        node.actionList?.any { it.id == AccessibilityNodeInfo.ACTION_LONG_CLICK } == true

    /**
     * Resolves an element by index (#1, #2, 1, 2, နံပါတ် ၁), exact/fuzzy text, or bidirectional synonym WITHOUT clicking.
     * Used by Teach Mode to draw an overlay ring at the target's exact screen coordinates.
     */
    fun resolveElement(target: String): ScreenElement? {
        val cleanTarget = target.trim()
        if (cleanTarget.isBlank()) return null
        pinSnapshotForCommand()

        val index = ScreenElementMatcher.parseElementIndex(cleanTarget)
        if (index != null) {
            val snapshot = getCachedElementsSnapshot()
            if (index in 1..snapshot.size) {
                return snapshot[index - 1]
            }
        }

        // Refresh cache if empty so Teach Mode works even if read_screen_contents wasn't called just before
        if (getCachedElementsSnapshot().isEmpty()) {
            dumpScreenContents()
        }
        val elements = getCachedElementsSnapshot()
        findMatchingCachedElement(elements, cleanTarget)?.let { return it }

        val synonymsList = ScreenElementMatcher.getSynonymsFor(cleanTarget)
        for (syn in synonymsList) {
            val found = findMatchingCachedElement(elements, syn)
            if (found != null) return found
        }
        return null
    }

    fun resolveCoordinates(target: String): Pair<Float, Float>? {
        ScreenElementMatcher.parsePointCoordinates(target)?.let { return it }
        val element = resolveElement(target) ?: return null
        if (!isValidOnScreenBounds(element.bounds)) return null
        return element.bounds.centerX().toFloat() to element.bounds.centerY().toFloat()
    }

    fun hasEditableField(): Boolean {
        val roots = collectInteractiveRoots()
        try {
            for (root in roots) {
                val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                if (focused != null) {
                    focused.recycle()
                    return true
                }
                val list = mutableListOf<AccessibilityNodeInfo>()
                collectAllNodes(root, list)
                val found = list.any { isEditableNode(it) && it.isVisibleToUser }
                list.forEach { it.recycle() }
                if (found) return true
            }
        } finally {
            roots.forEach { it.recycle() }
        }
        return false
    }

    private fun isEditableNode(node: AccessibilityNodeInfo): Boolean =
        node.isEditable || node.className?.toString()?.contains("EditText", ignoreCase = true) == true

    private fun findMatchingCachedElement(
        elements: List<ScreenElement>,
        rawTarget: String,
        preferEditable: Boolean = false
    ): ScreenElement? {
        if (rawTarget.isBlank() || elements.isEmpty()) return null
        val candidates = elements.map { el ->
            ScreenElementMatcher.MatchCandidate(
                index = el.index,
                text = el.text,
                contentDesc = el.contentDesc,
                hintText = el.hintText,
                resourceId = el.resourceId,
                isClickable = el.isClickable,
                isEditable = el.isEditable,
                isEnabled = el.isEnabled,
                isVisible = el.isVisibleToUser
            )
        }
        val bestIdx = ScreenElementMatcher.findBestCandidateIndex(candidates, rawTarget, preferEditable)
        return if (bestIdx >= 0) elements[bestIdx] else null
    }

    private fun findLiveNodeForElement(element: ScreenElement, roots: List<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
        val rect = Rect()
        var bestBoundsMatch: AccessibilityNodeInfo? = null
        for (root in roots) {
            val nodes = mutableListOf<AccessibilityNodeInfo>()
            collectAllNodes(root, nodes)
            for (node in nodes) {
                node.getBoundsInScreen(rect)
                if (rect == element.bounds) {
                    val nodeText = node.text?.toString()?.trim().orEmpty()
                    val nodeDesc = node.contentDescription?.toString()?.trim().orEmpty()
                    if (nodeText == element.text && nodeDesc == element.contentDesc.orEmpty()) {
                        // Exact match found; recycle others
                        for (other in nodes) if (other !== node) other.recycle()
                        bestBoundsMatch?.recycle()
                        return node
                    }
                    if (bestBoundsMatch == null) {
                        bestBoundsMatch = AccessibilityNodeInfo.obtain(node)
                    }
                }
                node.recycle()
            }
        }
        return bestBoundsMatch
    }

    /**
     * Finds and clicks a node by index number (#1, #2), text, contentDescription, or bidirectional synonym.
     */
    fun clickText(target: String): Boolean {
        val cleanTarget = target.trim()
        if (cleanTarget.isBlank()) return false
        pinSnapshotForCommand()
        val screenBounds = getScreenBounds()

        // 1. Check for index-based click (#1, #2, 1, 2, နံပါတ် ၁, etc.)
        val index = ScreenElementMatcher.parseElementIndex(cleanTarget)
        if (index != null) {
            val snapshot = getCachedElementsSnapshot()
            if (index in 1..snapshot.size) {
                val element = snapshot[index - 1]
                if (!isValidOnScreenBounds(element.bounds, screenBounds)) {
                    Log.w(TAG, "Cached element #$index has invalid/off-screen bounds: ${element.bounds}")
                    return false
                }
                val roots = collectInteractiveRoots()
                try {
                    val liveNode = findLiveNodeForElement(element, roots)
                    if (liveNode != null) {
                        val clicked = safeClickNode(liveNode)
                        liveNode.recycle()
                        if (clicked) return true
                    }
                } finally {
                    roots.forEach { it.recycle() }
                }
                Log.d(TAG, "Falling back to gesture tap for cached element #$index at ${element.bounds.centerX()}, ${element.bounds.centerY()}")
                return clickAt(element.bounds.centerX().toFloat(), element.bounds.centerY().toFloat())
            }
            return false
        }

        val roots = collectInteractiveRoots()
        if (roots.isEmpty()) return false
        try {
            // 2. Scored match across all interactive windows (exact > startsWith > token > contains)
            if (performScoredClick(roots, cleanTarget)) {
                return true
            }

            // 3. Bidirectional synonyms (English->Burmese and Burmese->English)
            val synonymsList = ScreenElementMatcher.getSynonymsFor(cleanTarget)
            if (synonymsList.isNotEmpty()) {
                Log.d(TAG, "No match for '$cleanTarget', trying synonyms: $synonymsList")
                for (syn in synonymsList) {
                    if (performScoredClick(roots, syn)) {
                        Log.d(TAG, "Successfully clicked synonym '$syn' for '$cleanTarget'")
                        return true
                    }
                }
            }
        } finally {
            roots.forEach { it.recycle() }
        }
        return false
    }

    private fun performScoredClick(roots: List<AccessibilityNodeInfo>, query: String): Boolean {
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        for (root in roots) {
            collectAllNodes(root, nodes)
        }
        if (nodes.isEmpty()) return false
        try {
            val screenBounds = getScreenBounds()
            val rect = Rect()
            val validNodes = mutableListOf<AccessibilityNodeInfo>()
            val candidates = mutableListOf<ScreenElementMatcher.MatchCandidate>()

            for (node in nodes) {
                if (!node.isVisibleToUser) continue
                node.getBoundsInScreen(rect)
                if (!isValidOnScreenBounds(rect, screenBounds)) continue

                val ownText = node.text?.toString()?.trim().orEmpty()
                val ownDesc = node.contentDescription?.toString()?.trim()
                val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) node.hintText?.toString()?.trim() else null
                val resId = node.viewIdResourceName?.substringAfterLast("/")?.trim()
                val clickable = node.isClickable || hasActionClick(node)
                val effectiveText = if (ownText.isBlank() && ownDesc.isNullOrBlank() && clickable) {
                    collectChildLabels(node)
                } else ownText

                if (effectiveText.isBlank() && ownDesc.isNullOrBlank() && hint.isNullOrBlank() && resId.isNullOrBlank()) {
                    continue
                }
                candidates.add(
                    ScreenElementMatcher.MatchCandidate(
                        index = validNodes.size + 1,
                        text = effectiveText,
                        contentDesc = ownDesc,
                        hintText = hint,
                        resourceId = resId,
                        isClickable = clickable,
                        isEditable = isEditableNode(node),
                        isEnabled = node.isEnabled,
                        isVisible = node.isVisibleToUser
                    )
                )
                validNodes.add(node)
            }

            val bestIdx = ScreenElementMatcher.findBestCandidateIndex(candidates, query)
            if (bestIdx >= 0) {
                return safeClickNode(validNodes[bestIdx])
            }
            return false
        } finally {
            nodes.forEach { it.recycle() }
        }
    }

    private fun safeClickNode(node: AccessibilityNodeInfo): Boolean {
        if (!node.isVisibleToUser) return false

        // Try node itself if enabled and clickable (either isClickable or ACTION_CLICK supported)
        if (node.isEnabled && (node.isClickable || hasActionClick(node)) &&
            node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        ) {
            return true
        }

        // Walk clickable ancestors
        var parent = node.parent
        while (parent != null) {
            if (parent.isEnabled && (parent.isClickable || hasActionClick(parent)) &&
                parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            ) {
                parent.recycle()
                return true
            }
            val nextParent = parent.parent
            parent.recycle()
            parent = nextParent
        }

        // Coordinate tap fallback: if ACTION_CLICK fails, perform touch gesture at element center
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (isValidOnScreenBounds(rect)) {
            Log.d(TAG, "ACTION_CLICK failed for node '${node.text ?: node.contentDescription}', falling back to coordinate tap at (${rect.centerX()}, ${rect.centerY()})")
            return clickAt(rect.centerX().toFloat(), rect.centerY().toFloat())
        }

        return false
    }

    private fun safeLongClickNode(node: AccessibilityNodeInfo): Boolean {
        if (!node.isVisibleToUser) return false
        if (node.isEnabled && (node.isLongClickable || hasActionLongClick(node)) &&
            node.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)
        ) {
            return true
        }
        var parent = node.parent
        while (parent != null) {
            if (parent.isEnabled && (parent.isLongClickable || hasActionLongClick(parent)) &&
                parent.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)
            ) {
                parent.recycle()
                return true
            }
            val nextParent = parent.parent
            parent.recycle()
            parent = nextParent
        }
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (isValidOnScreenBounds(rect)) {
            return longClickAt(rect.centerX().toFloat(), rect.centerY().toFloat())
        }
        return false
    }

    private fun collectAllNodes(
        node: AccessibilityNodeInfo,
        list: MutableList<AccessibilityNodeInfo>,
        depth: Int = 0
    ) {
        if (depth > MAX_DUMP_DEPTH || list.size >= MAX_DUMP_NODES * 2) return
        list.add(AccessibilityNodeInfo.obtain(node))
        for (i in 0 until node.childCount) {
            if (list.size >= MAX_DUMP_NODES * 2) break
            val child = node.getChild(i) ?: continue
            collectAllNodes(child, list, depth + 1)
            child.recycle()
        }
    }

    /**
     * Propagates short visible labels from non-clickable child nodes into clickable parent containers
     * (helps Jetpack Compose and RecyclerView cards where labels live on child TextViews).
     */
    private fun collectChildLabels(container: AccessibilityNodeInfo): String {
        val labels = mutableListOf<String>()
        var totalLen = 0
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            if (depth > 4 || labels.size >= MAX_PROPAGATED_LABELS || totalLen >= MAX_PROPAGATED_LENGTH) return
            for (i in 0 until n.childCount) {
                if (labels.size >= MAX_PROPAGATED_LABELS || totalLen >= MAX_PROPAGATED_LENGTH) break
                val child = n.getChild(i) ?: continue
                try {
                    if (!child.isVisibleToUser || child.isClickable) continue
                    val label = child.text?.toString()?.trim()?.takeIf { it.isNotBlank() }
                        ?: child.contentDescription?.toString()?.trim()?.takeIf { it.isNotBlank() }
                    if (label != null && label !in labels) {
                        val remaining = MAX_PROPAGATED_LENGTH - totalLen
                        val clipped = if (label.length > remaining) label.take(remaining) else label
                        labels.add(clipped)
                        totalLen += clipped.length
                    } else if (label == null) {
                        walk(child, depth + 1)
                    }
                } finally {
                    child.recycle()
                }
            }
        }
        walk(container, 0)
        return labels.joinToString(" · ")
    }

    /**
     * Long click on a target by text/index or coordinates.
     */
    fun longClickText(target: String): Boolean {
        val cleanTarget = target.trim()
        if (cleanTarget.isBlank()) return false
        pinSnapshotForCommand()
        val screenBounds = getScreenBounds()

        val index = ScreenElementMatcher.parseElementIndex(cleanTarget)
        if (index != null) {
            val snapshot = getCachedElementsSnapshot()
            if (index in 1..snapshot.size) {
                val element = snapshot[index - 1]
                if (!isValidOnScreenBounds(element.bounds, screenBounds)) return false
                val roots = collectInteractiveRoots()
                try {
                    val liveNode = findLiveNodeForElement(element, roots)
                    if (liveNode != null) {
                        val ok = safeLongClickNode(liveNode)
                        liveNode.recycle()
                        return ok
                    }
                } finally {
                    roots.forEach { it.recycle() }
                }
                return longClickAt(element.bounds.centerX().toFloat(), element.bounds.centerY().toFloat())
            }
            return false
        }

        val roots = collectInteractiveRoots()
        if (roots.isEmpty()) return false
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        try {
            for (root in roots) collectAllNodes(root, nodes)
            val rect = Rect()
            val validNodes = mutableListOf<AccessibilityNodeInfo>()
            val candidates = mutableListOf<ScreenElementMatcher.MatchCandidate>()
            for (node in nodes) {
                if (!node.isVisibleToUser) continue
                node.getBoundsInScreen(rect)
                if (!isValidOnScreenBounds(rect, screenBounds)) continue
                val ownText = node.text?.toString()?.trim().orEmpty()
                val ownDesc = node.contentDescription?.toString()?.trim()
                val effectiveText = if (ownText.isBlank() && ownDesc.isNullOrBlank() && node.isClickable) {
                    collectChildLabels(node)
                } else ownText
                if (effectiveText.isBlank() && ownDesc.isNullOrBlank()) continue
                candidates.add(
                    ScreenElementMatcher.MatchCandidate(
                        index = validNodes.size + 1,
                        text = effectiveText,
                        contentDesc = ownDesc,
                        resourceId = node.viewIdResourceName?.substringAfterLast("/")?.trim(),
                        isClickable = node.isClickable || node.isLongClickable,
                        isEditable = isEditableNode(node),
                        isEnabled = node.isEnabled,
                        isVisible = node.isVisibleToUser
                    )
                )
                validNodes.add(node)
            }
            val bestIdx = ScreenElementMatcher.findBestCandidateIndex(candidates, cleanTarget)
            if (bestIdx >= 0) {
                return safeLongClickNode(validNodes[bestIdx])
            }
            return false
        } finally {
            nodes.forEach { it.recycle() }
            roots.forEach { it.recycle() }
        }
    }

    /**
     * Scrolls the screen in the specified direction.
     * @param direction "up", "down", "left", "right", "top", "bottom"
     */
    fun scroll(direction: String): Boolean {
        val dir = direction.lowercase(Locale.ROOT).trim()
        val isVertical = dir in listOf("up", "down", "forward", "backward", "top", "bottom")

        if (dir == "top" || dir == "bottom") {
            val swipeDir = if (dir == "top") "up" else "down"
            return performSequentialSwipes(swipeDir, count = 3)
        }

        val root = rootInActiveWindow
        var success = false

        if (root != null) {
            try {
                val scrollableNode = findBestScrollableNode(root, isVertical)
                if (scrollableNode != null) {
                    val action = when (dir) {
                        "up", "backward" -> AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                        "down", "forward" -> AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                        "left" -> AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                        "right" -> AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                        else -> AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                    }
                    success = scrollableNode.performAction(action)
                    scrollableNode.recycle()
                }
            } finally {
                root.recycle()
            }
        }

        // Fallback to physical swipe gesture if node scroll failed
        if (!success) {
            Log.d(TAG, "Scroll action failed, trying swipe gesture fallback for '$dir'")
            success = performSwipeGesture(dir)
        }

        return success
    }

    /**
     * Executes [count] swipes strictly sequentially so gestures never cancel one another.
     * On background threads waits for each completion; on the main thread chains via callback.
     */
    private fun performSequentialSwipes(direction: String, count: Int): Boolean {
        if (count <= 0) return false
        val isMainThread = Looper.myLooper() == Looper.getMainLooper()
        if (!isMainThread) {
            var anyOk = false
            for (i in 0 until count) {
                if (performSwipeGesture(direction, awaitCompletion = true)) anyOk = true
            }
            return anyOk
        }
        val (sx, sy, ex, ey) = computeSafeSwipeCoords(direction)
        return dispatchChainedSwipes(sx, sy, ex, ey, remaining = count, durationMs = 280L)
    }

    private fun dispatchChainedSwipes(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        remaining: Int,
        durationMs: Long
    ): Boolean {
        if (remaining <= 0) return true
        val path = Path().apply {
            moveTo(startX, startY)
            lineTo(endX, endY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        val callback = object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                if (remaining > 1) {
                    screenRefreshHandler.postDelayed({
                        dispatchChainedSwipes(startX, startY, endX, endY, remaining - 1, durationMs)
                    }, 60L)
                }
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                Log.w(TAG, "Chained swipe cancelled with $remaining remaining")
            }
        }
        return dispatchGesture(gesture, callback, screenRefreshHandler)
    }

    private fun findBestScrollableNode(root: AccessibilityNodeInfo, isVertical: Boolean): AccessibilityNodeInfo? {
        val list = mutableListOf<AccessibilityNodeInfo>()
        findScrollableNodes(root, list)
        if (list.isEmpty()) return null

        val candidates = list.filter { node ->
            val className = node.className?.toString() ?: ""
            if (isVertical) {
                !className.contains("HorizontalScrollView", ignoreCase = true)
            } else {
                className.contains("HorizontalScrollView", ignoreCase = true) ||
                    className.contains("ViewPager", ignoreCase = true)
            }
        }

        val chosenList = if (candidates.isNotEmpty()) candidates else list
        val best = chosenList.maxByOrNull { getNodeArea(it) }

        for (node in list) {
            if (node != best) {
                node.recycle()
            }
        }
        return best
    }

    private fun findScrollableNodes(node: AccessibilityNodeInfo, list: MutableList<AccessibilityNodeInfo>) {
        if (node.isScrollable && node.isVisibleToUser) {
            list.add(AccessibilityNodeInfo.obtain(node))
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            findScrollableNodes(child, list)
            child.recycle()
        }
    }

    private fun getNodeArea(node: AccessibilityNodeInfo): Int {
        val rect = Rect()
        node.getBoundsInScreen(rect)
        return rect.width() * rect.height()
    }

    private data class SwipeCoords(val startX: Float, val startY: Float, val endX: Float, val endY: Float)

    /**
     * Uses WindowMetrics (API 30+) with system/gesture inset safe margins so swipes
     * never accidentally trigger Android edge Back/Home navigation gestures.
     */
    private fun computeSafeSwipeCoords(direction: String): SwipeCoords {
        val edgePadPx = (24f * resources.displayMetrics.density).coerceAtLeast(32f)
        val safeLeft: Float
        val safeTop: Float
        val safeRight: Float
        val safeBottom: Float

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val wm = getSystemService(WindowManager::class.java)
            if (wm != null) {
                val metrics = wm.currentWindowMetrics
                val bounds = metrics.bounds
                val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                    WindowInsets.Type.systemBars() or
                        WindowInsets.Type.systemGestures() or
                        WindowInsets.Type.displayCutout()
                )
                safeLeft = bounds.left + insets.left + edgePadPx
                safeTop = bounds.top + insets.top + edgePadPx
                safeRight = bounds.right - insets.right - edgePadPx
                safeBottom = bounds.bottom - insets.bottom - edgePadPx
            } else {
                val dm = resources.displayMetrics
                safeLeft = dm.widthPixels * 0.15f
                safeTop = dm.heightPixels * 0.15f
                safeRight = dm.widthPixels * 0.85f
                safeBottom = dm.heightPixels * 0.85f
            }
        } else {
            val dm = resources.displayMetrics
            safeLeft = (dm.widthPixels * 0.12f).coerceAtLeast(edgePadPx)
            safeTop = (dm.heightPixels * 0.15f).coerceAtLeast(edgePadPx)
            safeRight = (dm.widthPixels * 0.88f).coerceAtMost(dm.widthPixels - edgePadPx)
            safeBottom = (dm.heightPixels * 0.85f).coerceAtMost(dm.heightPixels - edgePadPx)
        }

        val safeW = (safeRight - safeLeft).coerceAtLeast(100f)
        val safeH = (safeBottom - safeTop).coerceAtLeast(100f)
        val centerX = safeLeft + safeW * 0.5f
        val centerY = safeTop + safeH * 0.5f

        return when (direction.lowercase(Locale.ROOT).trim()) {
            "up", "backward" -> SwipeCoords(centerX, safeTop + safeH * 0.15f, centerX, safeTop + safeH * 0.85f)
            "down", "forward" -> SwipeCoords(centerX, safeTop + safeH * 0.85f, centerX, safeTop + safeH * 0.15f)
            "left" -> SwipeCoords(safeLeft + safeW * 0.12f, centerY, safeLeft + safeW * 0.88f, centerY)
            "right" -> SwipeCoords(safeLeft + safeW * 0.88f, centerY, safeLeft + safeW * 0.12f, centerY)
            else -> SwipeCoords(centerX, safeTop + safeH * 0.85f, centerX, safeTop + safeH * 0.15f)
        }
    }

    private fun performSwipeGesture(direction: String, awaitCompletion: Boolean = false): Boolean {
        val c = computeSafeSwipeCoords(direction)
        return swipe(c.startX, c.startY, c.endX, c.endY, 320L, awaitCompletion)
    }

    /**
     * Dispatches a gesture with a GestureResultCallback.
     * When called off the main thread and [awaitCompletion] is true, waits up to a short
     * bounded timeout so completion/cancellation is observed cleanly without ever blocking Main.
     */
    private fun dispatchGestureTracked(
        gesture: GestureDescription,
        durationMs: Long,
        awaitCompletion: Boolean = false
    ): Boolean {
        val isMainThread = Looper.myLooper() == Looper.getMainLooper()
        if (isMainThread || !awaitCompletion) {
            return dispatchGesture(gesture, object : GestureResultCallback() {
                override fun onCancelled(gestureDescription: GestureDescription?) {
                    Log.w(TAG, "Gesture cancelled")
                }
            }, screenRefreshHandler)
        }

        val latch = CountDownLatch(1)
        val completed = AtomicBoolean(false)
        val dispatched = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                completed.set(true)
                latch.countDown()
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                completed.set(false)
                latch.countDown()
            }
        }, screenRefreshHandler)
        if (!dispatched) return false

        val timeoutMs = (durationMs + 250L).coerceIn(250L, 900L)
        return try {
            if (latch.await(timeoutMs, TimeUnit.MILLISECONDS)) completed.get() else true
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }

    fun swipe(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long = 300,
        awaitCompletion: Boolean = false
    ): Boolean {
        val swipePath = Path().apply {
            moveTo(startX, startY)
            lineTo(endX, endY)
        }
        val gestureBuilder = GestureDescription.Builder()
        val stroke = GestureDescription.StrokeDescription(swipePath, 0, durationMs)
        gestureBuilder.addStroke(stroke)
        return dispatchGestureTracked(gestureBuilder.build(), durationMs, awaitCompletion)
    }

    /**
     * Click at specific coordinates on the screen.
     */
    fun clickAt(x: Float, y: Float): Boolean {
        if (!x.isFinite() || !y.isFinite() || x < 0f || y < 0f) return false
        val clickPath = Path().apply {
            moveTo(x, y)
        }
        val gestureBuilder = GestureDescription.Builder()
        val stroke = GestureDescription.StrokeDescription(clickPath, 0, 80)
        gestureBuilder.addStroke(stroke)
        return dispatchGestureTracked(gestureBuilder.build(), 80L, awaitCompletion = false)
    }

    /**
     * Long press at specific coordinates.
     */
    fun longClickAt(x: Float, y: Float, durationMs: Long = 650): Boolean {
        if (!x.isFinite() || !y.isFinite() || x < 0f || y < 0f) return false
        val clickPath = Path().apply {
            moveTo(x, y)
        }
        val gestureBuilder = GestureDescription.Builder()
        val stroke = GestureDescription.StrokeDescription(clickPath, 0, durationMs)
        gestureBuilder.addStroke(stroke)
        return dispatchGestureTracked(gestureBuilder.build(), durationMs, awaitCompletion = false)
    }

    /**
     * Double click at specific coordinates without blocking the Main thread.
     */
    fun doubleClickAt(x: Float, y: Float): Boolean {
        if (!x.isFinite() || !y.isFinite() || x < 0f || y < 0f) return false
        val firstPath = Path().apply { moveTo(x, y) }
        val firstGesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(firstPath, 0, 60L))
            .build()
        return dispatchGesture(firstGesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                screenRefreshHandler.postDelayed({ clickAt(x, y) }, 60L)
            }
        }, screenRefreshHandler)
    }

    private fun setNodeTextWithPasteFallback(node: AccessibilityNodeInfo, text: String): Boolean {
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            return true
        }

        // Clipboard + ACTION_PASTE fallback for WebView / custom inputs
        if (text.isNotEmpty()) {
            return try {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
                node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                val clip = ClipData.newPlainText("VoiceBrainInput", text)
                cm.setPrimaryClip(clip)
                node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            } catch (e: Exception) {
                Log.w(TAG, "ACTION_PASTE fallback failed", e)
                false
            }
        }
        // Clear fallback: select all text then clear
        val existingLen = node.text?.length ?: 0
        if (existingLen > 0) {
            val selArgs = Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, existingLen)
            }
            node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs)
            return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        }
        return false
    }

    /**
     * Input text into currently focused input field or target field.
     */
    fun inputText(text: String, targetField: String? = null): Boolean {
        val roots = collectInteractiveRoots()
        if (roots.isEmpty()) return false
        try {
            // If targetField specified, find and focus the highest-scoring editable field
            if (!targetField.isNullOrBlank()) {
                val nodes = mutableListOf<AccessibilityNodeInfo>()
                try {
                    for (root in roots) collectAllNodes(root, nodes)
                    val editableNodes = nodes.filter { isEditableNode(it) && it.isVisibleToUser }
                    val candidates = editableNodes.mapIndexed { idx, node ->
                        ScreenElementMatcher.MatchCandidate(
                            index = idx + 1,
                            text = node.text?.toString().orEmpty(),
                            contentDesc = node.contentDescription?.toString(),
                            hintText = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) node.hintText?.toString() else null,
                            resourceId = node.viewIdResourceName?.substringAfterLast("/")?.trim(),
                            isClickable = node.isClickable,
                            isEditable = true,
                            isEnabled = node.isEnabled,
                            isVisible = node.isVisibleToUser
                        )
                    }
                    val bestIdx = ScreenElementMatcher.findBestCandidateIndex(candidates, targetField, preferEditable = true)
                    if (bestIdx >= 0) {
                        val node = editableNodes[bestIdx]
                        node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                        return setNodeTextWithPasteFallback(node, text)
                    }
                } finally {
                    nodes.forEach { it.recycle() }
                }
            }

            // Try currently focused input node across interactive windows
            for (root in roots) {
                val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                if (focused != null) {
                    try {
                        if (setNodeTextWithPasteFallback(focused, text)) return true
                    } finally {
                        focused.recycle()
                    }
                }
            }

            // Fallback: find any visible editable node on screen
            val nodes = mutableListOf<AccessibilityNodeInfo>()
            try {
                for (root in roots) collectAllNodes(root, nodes)
                val editableNode = nodes.firstOrNull { isEditableNode(it) && it.isVisibleToUser }
                if (editableNode != null) {
                    editableNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    return setNodeTextWithPasteFallback(editableNode, text)
                }
            } finally {
                nodes.forEach { it.recycle() }
            }
            return false
        } finally {
            roots.forEach { it.recycle() }
        }
    }

    /**
     * Clear text in focused or editable field.
     */
    fun clearText(): Boolean {
        return inputText("")
    }

    /**
     * Perform system actions like BACK, HOME, RECENTS, NOTIFICATIONS, QUICK_SETTINGS, LOCK, SCREENSHOT.
     */
    fun performSystem(action: String): Boolean {
        val act = action.lowercase(Locale.ROOT).trim()
        val globalAction = when (act) {
            "back", "နောက်ဆုတ်", "အနောက်သို့" -> GLOBAL_ACTION_BACK
            "home", "မူလမျက်နှာပြင်" -> GLOBAL_ACTION_HOME
            "recents", "recent_apps", "လတ်တလောသုံးအက်ပ်များ", "ရှေ့တိုး" -> GLOBAL_ACTION_RECENTS
            "notifications", "နိုတီ", "အသိပေးချက်များ" -> GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings", "အမြန်ဆက်တင်များ" -> GLOBAL_ACTION_QUICK_SETTINGS
            "power_dialog", "ပါဝါ" -> GLOBAL_ACTION_POWER_DIALOG
            "split_screen", "စခရင်နှစ်ခြမ်းခွဲ" -> GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN
            "lock_screen", "စခရင်ပိတ်" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) GLOBAL_ACTION_LOCK_SCREEN else return false
            "take_screenshot", "screenshot", "စခရင်ရှော့" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) GLOBAL_ACTION_TAKE_SCREENSHOT else return false
            "dismiss_notifications" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE else return false
            else -> return false
        }
        return performGlobalAction(globalAction)
    }

    /**
     * Traverses interactive windows (active app + dialogs/bottom sheets/system popups),
     * indexes visible interactive elements with [#1], [#2], and dumps them into a structured string.
     */
    fun dumpScreenContents(fromBackgroundEvent: Boolean = false): String {
        val roots = collectInteractiveRoots()
        if (roots.isEmpty()) {
            Log.w(TAG, "dumpScreenContents: no interactive windows available")
            return "မျက်နှာပြင်တွင် စာသားများ မတွေ့ရပါ သို့မဟုတ် Accessibility Service ခွင့်ပြုချက် ပိတ်ထားသည်။"
        }

        val stagedElements = mutableListOf<ScreenElement>()
        val sb = StringBuilder()
        val screenBounds = getScreenBounds()

        try {
            for (root in roots) {
                if (stagedElements.size >= MAX_DUMP_NODES) break
                val activePackage = root.packageName?.toString() ?: ""
                if (activePackage.isNotBlank()) {
                    sb.append("📱 [Active App: $activePackage]\n")
                }
                traverseAndDump(root, sb, 0, stagedElements, screenBounds)
            }
        } finally {
            roots.forEach { it.recycle() }
        }

        synchronized(elementsLock) {
            cachedElements.clear()
            cachedElements.addAll(stagedElements)
        }

        val result = sb.toString().trim()
        val finalResult = if (result.isEmpty()) "မျက်နှာပြင်တွင် စာသားများ မတွေ့ရပါ။" else result
        lastScreenDump = finalResult
        lastScreenDumpAtMs = System.currentTimeMillis()
        if (!fromBackgroundEvent) {
            pinSnapshotForCommand()
        }
        return finalResult
    }

    private fun traverseAndDump(
        node: AccessibilityNodeInfo?,
        sb: StringBuilder,
        depth: Int,
        stagedElements: MutableList<ScreenElement>,
        screenBounds: Rect
    ) {
        if (node == null || depth > MAX_DUMP_DEPTH || stagedElements.size >= MAX_DUMP_NODES) return
        if (!node.isVisibleToUser) return

        val rect = Rect()
        node.getBoundsInScreen(rect)
        val onScreen = isValidOnScreenBounds(rect, screenBounds)

        val rawText = node.text?.toString()?.trim()
        val contentDesc = node.contentDescription?.toString()?.trim()
        val hintText = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) node.hintText?.toString()?.trim() else null
        val resId = node.viewIdResourceName?.substringAfterLast("/")?.trim()
        val className = node.className?.toString()?.substringAfterLast(".")?.trim() ?: "View"

        val clickable = node.isClickable || hasActionClick(node)
        val editable = isEditableNode(node)
        val isInteractive = clickable || editable || node.isScrollable || node.isCheckable

        // Propagate labels from non-clickable children into clickable parent containers
        // (crucial for Jetpack Compose and RecyclerView cards).
        val propagatedText = if (rawText.isNullOrBlank() && contentDesc.isNullOrBlank() && clickable) {
            collectChildLabels(node).takeIf { it.isNotBlank() }
        } else null

        val effectiveText = rawText?.takeIf { it.isNotBlank() } ?: propagatedText

        val displayText = when {
            !effectiveText.isNullOrBlank() -> effectiveText
            !contentDesc.isNullOrBlank() -> contentDesc
            !hintText.isNullOrBlank() -> "Hint: $hintText"
            !resId.isNullOrBlank() -> "[$resId]"
            else -> null
        }

        if (onScreen && (displayText != null || isInteractive)) {
            val flags = mutableListOf<String>()
            if (clickable) flags.add("Clickable")
            if (editable) flags.add("Editable")
            if (node.isScrollable) flags.add("Scrollable")
            if (node.isCheckable) flags.add(if (node.isChecked) "Checked" else "Unchecked")
            if (node.isSelected) flags.add("Selected")
            if (node.isFocused) flags.add("Focused")
            if (!node.isEnabled) flags.add("Disabled")

            val elementIndex = stagedElements.size + 1
            stagedElements.add(
                ScreenElement(
                    index = elementIndex,
                    text = effectiveText ?: "",
                    contentDesc = contentDesc,
                    resourceId = resId,
                    className = className,
                    bounds = Rect(rect),
                    isClickable = clickable,
                    isEditable = editable,
                    isEnabled = node.isEnabled,
                    isVisibleToUser = node.isVisibleToUser,
                    hintText = hintText
                )
            )

            val label = displayText ?: "[$className]"
            val boundsStr = " [Pos: ${rect.centerX()},${rect.centerY()}]"
            val flagStr = if (flags.isNotEmpty()) " [${flags.joinToString(", ")}]" else ""
            val indent = "  ".repeat(depth.coerceAtMost(3))

            sb.append("$indent[#$elementIndex] $label ($className)$flagStr$boundsStr\n")
        }

        for (i in 0 until node.childCount) {
            if (stagedElements.size >= MAX_DUMP_NODES) break
            val child = node.getChild(i) ?: continue
            traverseAndDump(child, sb, depth + 1, stagedElements, screenBounds)
            child.recycle()
        }
    }
}
