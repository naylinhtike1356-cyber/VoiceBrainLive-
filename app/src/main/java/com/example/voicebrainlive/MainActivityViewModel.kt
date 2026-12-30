package com.example.voicebrainlive

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.voicebrainlive.audio.AudioFocusHelper
import com.example.voicebrainlive.audio.AudioPlayerHelper
import com.example.voicebrainlive.audio.AudioRecorderHelper
import com.example.voicebrainlive.audio.PlaybackDrainLease
import com.example.voicebrainlive.commands.PhoneCommandExecutor
import com.example.voicebrainlive.gemini.GeminiLiveClient
import com.example.voicebrainlive.learning.LearnedIntentExecutor
import com.example.voicebrainlive.learning.UserUtteranceContext
import com.example.voicebrainlive.memory.BehaviorMemory
import com.example.voicebrainlive.memory.PersonalSystemInstructionBuilder
import com.example.voicebrainlive.memory.SessionContextProvider
import com.example.voicebrainlive.memory.SimpleConversationStorage
import com.example.voicebrainlive.usecases.GetProactiveContextUseCase
import com.example.voicebrainlive.usecases.GetRecentContextUseCase
import com.example.voicebrainlive.usecases.SummarizeSessionUseCase
import com.example.voicebrainlive.usecases.VectorMemorySearchUseCase
import com.example.voicebrainlive.weather.WeatherNarrative
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * State representing the assistant's current lifecycle and interaction status.
 */
sealed class AssistantState {
    object Idle : AssistantState()
    object Connecting : AssistantState()
    object Connected : AssistantState()
    object Listening : AssistantState()
    object Processing : AssistantState()
    object Speaking : AssistantState()
    data class Error(val message: String) : AssistantState()
}

/**
 * Phase 5.2: MainActivity ViewModel - Reactive StateFlow upgrade
 */
class MainActivityViewModel(application: Application) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow<AssistantState>(AssistantState.Idle)
    val uiState = _uiState.asStateFlow()

    private val _transcript = MutableStateFlow("")
    val transcript = _transcript.asStateFlow()

    private val _statusMessage = MutableStateFlow("")
    val statusMessage = _statusMessage.asStateFlow()

    fun updateTranscript(text: String) {
        _transcript.value = text
    }

    fun notifyUserChatMessage(text: String) {
        com.example.voicebrainlive.commands.ChatUiBridge.notifyUser(text)
    }

    fun updateStatus(text: String) {
        _statusMessage.value = text
    }

    fun updateState(state: AssistantState) {
        _uiState.update { state }
    }

    fun hasUsableGeminiApiKey(): Boolean = SettingsActivity.hasUsableGeminiApiKey(app)

    private val app = application

    lateinit var geminiClient: GeminiLiveClient
        private set
    lateinit var audioRecorder: AudioRecorderHelper
        private set
    lateinit var audioPlayer: AudioPlayerHelper
        private set
    lateinit var phoneExecutor: PhoneCommandExecutor
        private set
    lateinit var geminiNano: GeminiNanoHelper
        private set

    var isFirstAudioChunkOfTurn = true
    private var focusUnavailableForTurn = false
    private val playbackDrainLease = PlaybackDrainLease()
    private var playbackDrainJob: Job? = null
    private var setupTimeoutJob: Job? = null
    private var memoryRefreshJob: Job? = null
    private var voiceFastPathJob: Job? = null
    private var lastVoiceFastPathPhrase = ""
    private var lastVoiceFastPathAt = 0L

    /** Listener - MainActivity က သတ်မှတ်မယ် */
    var listener: MainActivityViewModelListener? = null

    val isClientInitialized: Boolean
        get() = ::geminiClient.isInitialized

    fun getApiKey(): String = if (::geminiClient.isInitialized) geminiClient.getApiKey() else ""

    private var isInitializing = false
    private var pendingConnect = false

    // FIX: Declare variables BEFORE callbacks so they can be captured
    private var currentAiResponse = ""
    private var currentUserInput = "🎤"
    private val currentSessionId = SimpleConversationStorage.MAIN_CHAT_SESSION

    fun getChatSessionId(): String = currentSessionId

    @Synchronized
    private fun ensurePhoneExecutor(newUserInput: Boolean = false): PhoneCommandExecutor {
        // Disconnect invalidates the old executor. Only a new manual command can
        // start another session. Never replay a previous tool or queued approval.
        if (!::phoneExecutor.isInitialized || (newUserInput && !phoneExecutor.isAuthorizationSessionOpen())) {
            phoneExecutor = PhoneCommandExecutor(app)
        }
        return phoneExecutor
    }

    suspend fun executeLocalTextCommand(text: String): String = withContext(Dispatchers.IO) {
        UserUtteranceContext.set(text)
        val executor = ensurePhoneExecutor(newUserInput = true)
        com.example.voicebrainlive.usecases.AutomationCommandRunner(app).runVoiceRoutine(text)?.let {
            return@withContext formatLocalCommandResult(it)
        }
        com.example.voicebrainlive.commands.ReviewedMessageInput.execute(text,
            { phoneExecutor === executor },executor::executeExplicit)?.let{return@withContext formatLocalCommandResult(it)}
        com.example.voicebrainlive.commands.ReviewedCallInput.execute(text,
            { phoneExecutor === executor },executor::executeExplicit)?.let{return@withContext formatLocalCommandResult(it)}
        com.example.voicebrainlive.commands.OfflineDirectCommands.execute(text,
            { phoneExecutor === executor }, executor::executeAsync)?.let { return@withContext formatLocalCommandResult(it) }
        com.example.voicebrainlive.commands.CompoundCommandExecutor.execute(text,
            { phoneExecutor === executor }, executor::executeAsync)?.let { return@withContext it }
        tryFastPathCommand(text)?.let { return@withContext formatLocalCommandResult(it.resultMessage) }

        val match = OfflineCommandMatcher.match(text)
        if (match == null) {
            app.getString(R.string.please_add_api_key)
        } else {
            val result = executor.executeAsync(match.first, match.second, match.third)
            com.example.voicebrainlive.learning.IntentPatternLearner.observe(app, text, match.first, match.second, match.third, result)
            formatLocalCommandResult(result)
        }
    }

    /**
     * Unified processor for typed text and chat messages.
     * Routes through fast-path, offline commands, or online Gemini Live API.
     */
    fun processUserText(text: String) {
        val trimmed = text.trim()
        if (trimmed.isBlank()) return

        val privateRequest = when {
            com.example.voicebrainlive.commands.ReviewedMessageInput.target(trimmed) != null -> "စာပို့ရန် အမိန့်"
            com.example.voicebrainlive.commands.ReviewedCallInput.target(trimmed) != null -> "ဖုန်းခေါ်ရန် အမိန့်"
            else -> null
        }
        currentUserInput = privateRequest ?: trimmed
        UserUtteranceContext.set(if (privateRequest == null) trimmed else null)
        _transcript.value = privateRequest ?: trimmed
        com.example.voicebrainlive.commands.ChatUiBridge.notifyUser(privateRequest ?: trimmed)

        viewModelScope.launch {
            // Explicit local controls precede learning, connectivity checks and every model/planner.
            val executor = ensurePhoneExecutor(newUserInput = true)
            val direct = com.example.voicebrainlive.usecases.AutomationCommandRunner(app).runVoiceRoutine(trimmed)
                ?: com.example.voicebrainlive.commands.ReviewedMessageInput.execute(trimmed,
                { phoneExecutor === executor },executor::executeExplicit)
                ?: com.example.voicebrainlive.commands.ReviewedCallInput.execute(trimmed,
                { phoneExecutor === executor },executor::executeExplicit) ?: com.example.voicebrainlive.commands.OfflineDirectCommands.execute(trimmed,
                { phoneExecutor === executor }, executor::executeAsync) ?: com.example.voicebrainlive.commands.CompoundCommandExecutor.execute(trimmed,
                { phoneExecutor === executor }, executor::executeAsync)
            if (direct != null) {
                if (phoneExecutor !== executor) return@launch
                if (isClientInitialized) geminiClient.invalidateAgentContext()
                val display = formatLocalCommandResult(direct)
                _statusMessage.value = display
                _transcript.value = display
                com.example.voicebrainlive.commands.ChatUiBridge.notifyAssistant(display)
                if(privateRequest == null){saveConversationMemory(trimmed, display);VoiceHistory.add(app, trimmed, display)}
                listener?.onSpeakOfflineResponse(display)
                return@launch
            }
            val missionResult = tryAutonomousMission(trimmed, executor)
            if (missionResult != null) {
                if (phoneExecutor !== executor) return@launch
                val display = formatLocalCommandResult(missionResult)
                _statusMessage.value = "Agent ပြီးဆုံးပါပြီ"
                _transcript.value = display
                com.example.voicebrainlive.commands.ChatUiBridge.notifyAssistant(display)
                saveConversationMemory(trimmed, display)
                VoiceHistory.add(app, trimmed, display)
                listener?.onSpeakOfflineResponse(display)
                return@launch
            }
            // 1. Check Fast-Path Learned Intent
            val fast = tryFastPathCommand(trimmed)
            if (fast != null) {
                val spoken = fast.spokenHint.ifBlank { fast.resultMessage }
                val display = formatLocalCommandResult(fast.resultMessage)
                _statusMessage.value = spoken
                _transcript.value = display
                com.example.voicebrainlive.commands.ChatUiBridge.notifyAssistant(spoken)
                saveConversationMemory(trimmed, spoken)
                VoiceHistory.add(app, trimmed, spoken)
                listener?.onSpeakOfflineResponse(display)
                return@launch
            }

            // 2. If Offline or No Valid Gemini Key, execute local offline commands
            if (!NetworkUtils.isOnline(app) || !hasUsableGeminiApiKey()) {
                val localResult = executeLocalTextCommand(trimmed)
                _statusMessage.value = "Offline"
                _transcript.value = localResult
                com.example.voicebrainlive.commands.ChatUiBridge.notifyAssistant(localResult)
                saveConversationMemory(trimmed, localResult)
                VoiceHistory.add(app, trimmed, localResult)
                listener?.onSpeakOfflineResponse(localResult)
                return@launch
            }

            // 3. Online with Gemini Live Client
            if (!isClientInitialized) {
                initClientWithCache()
            }
            if (!geminiClient.isConnected()) {
                connect(requestMic = false)
            }
            _uiState.update { AssistantState.Processing }
            _statusMessage.value = "Processing..."
            geminiClient.sendTextInput(trimmed)
        }
    }

    /**
     * If we already learned this phrase, run the command directly (no Gemini round-trip).
     */
    suspend fun tryFastPathCommand(text: String): LearnedIntentExecutor.FastPathResult? {
        if (!::phoneExecutor.isInitialized) return null
        return LearnedIntentExecutor.tryExecute(app, text, phoneExecutor)
    }

    private suspend fun tryAutonomousMission(text: String, executor: PhoneCommandExecutor): String? {
        val lower = text.trim().lowercase()
        return when {
            lower.startsWith("agent:") || lower.startsWith("jarvis:") -> {
                val goal = text.substringAfter(':').trim()
                if (goal.isBlank()) null else executor.executeAsync("run_agent_goal", goal, null)
            }
            lower == "မနက်ခင်း အစီအစဉ် ပြောပြပေး" || lower == "morning brief" || lower == "မနက်ခင်း အစီအစဉ်" ->
                executor.executeAsync("get_morning_brief", text, null)
            lower == "garmin connect စစ်ပြီး ကျန်းမာရေး အကြံပေးပါ" ||
                ((lower.contains("garmin") || lower.contains("germin") || lower.contains("ဂါမင်")) &&
                    (lower.contains("စစ်") || lower.contains("ကျန်းမာ") || lower.contains("အကြံ") || lower.contains("health"))) ->
                executor.executeAsync("inspect_garmin_connect", "all", null)
            lower == "ai technology news ရှာပြီး notion ထဲ သိမ်းပေး" ->
                executor.executeAsync("research_to_notion", "AI technology news", null)
            else -> null
        }
    }

    private fun scheduleVoiceFastPath(transcript: String) {
        voiceFastPathJob?.cancel()
        voiceFastPathJob = viewModelScope.launch {
            delay(700)
            val state = _uiState.value
            if (state is AssistantState.Processing || state is AssistantState.Speaking) return@launch
            val phrase = transcript.trim()
            if (phrase.length < 4) return@launch
            val now = System.currentTimeMillis()
            if (phrase == lastVoiceFastPathPhrase && now - lastVoiceFastPathAt < 5000) return@launch

            val result = withContext(Dispatchers.IO) {
                LearnedIntentExecutor.tryExecuteConfirmedVoice(app, phrase, ensurePhoneExecutor())
            } ?: return@launch

            lastVoiceFastPathPhrase = phrase
            lastVoiceFastPathAt = now
            _statusMessage.value = result.spokenHint
            listener?.onSpeakOfflineResponse(formatLocalCommandResult(result.resultMessage))
            com.example.voicebrainlive.commands.ChatUiBridge.notifyAssistant(result.spokenHint)
        }
    }

    private fun formatLocalCommandResult(result: String): String {
        if (result.startsWith("WEATHER_DATA|")) {
            return WeatherNarrative.formatIfStructured(result)
        }
        return com.example.voicebrainlive.commands.CommandResultFormatter.format(result)
    }

    /**
     * Instant initialization using persistent cache.
     */
    fun initClientWithCache() {
        val cached = SessionContextProvider.getPersistentContext(app)
        initClientInternal(cached, "")
    }

    /**
     * Load context (memory + proactive) and initialize client.
     */
    suspend fun loadContextAndInit(): Pair<String, String> = withContext(Dispatchers.IO) {
        isInitializing = true
        val apiKey = SettingsActivity.getGeminiApiKey(app)
        val getRecent = GetRecentContextUseCase(app)
        val getProactive = GetProactiveContextUseCase(app)
        
        val memoryContext = getRecent(apiKey)
        val proactiveContext = getProactive()
        
        isInitializing = false
        Pair(memoryContext, proactiveContext)
    }

    /**
     * Initialize client with loaded context.
     */
    fun initClient(memoryContext: String, proactiveContext: String) {
        initClientInternal(memoryContext, proactiveContext)
        
        if (pendingConnect) {
            pendingConnect = false
            connect()
        }
    }

    private fun initClientInternal(memoryContext: String, proactiveContext: String) {

        if (::geminiClient.isInitialized) {
            if (geminiClient.isConnected()) return
            try { geminiClient.disconnect() } catch (_: Exception) { }
        }
        val apiKey = SettingsActivity.getGeminiApiKey(app)
        val voice = SettingsActivity.getVoice(app)
        val geminiModel = SettingsActivity.getGeminiModel(app)
        if (::phoneExecutor.isInitialized) phoneExecutor.invalidateApprovals()
        phoneExecutor = PhoneCommandExecutor(app)

        val gemPrompt = phoneExecutor.getActiveGemSystemPrompt()
        val basePrefs = UserPreferences.toSystemInstructionString(app)
        val personalInstruction = PersonalSystemInstructionBuilder.build(app, basePrefs)

        val systemExtra = personalInstruction +
            (if (memoryContext.isNotBlank()) "\n\n$memoryContext" else "") +
            (if (gemPrompt.isNotBlank()) "\n\n[Active Assistant Mode]: $gemPrompt" else "") +
            (if (proactiveContext.isNotBlank()) "\n\n[Context]: $proactiveContext" else "")

        _statusMessage.value = "Initializing memory..."


        geminiClient = GeminiLiveClient(apiKey, model = geminiModel, voice = voice, systemInstructionExtra = systemExtra, automationContext = app) { cmd, target, value ->
            _uiState.update { AssistantState.Processing }
            val rawResult = phoneExecutor.executeAsync(cmd, target, value)
            val result = WeatherNarrative.formatIfStructured(rawResult)
            
            if (cmd in listOf("get_battery_status", "get_wifi_status", "get_bluetooth_status")) {
                listener?.onSpeakOfflineResponse(result)
            }
            if (cmd in listOf("switch_gem", "change_gem", "use_gem")) {
                listener?.onSyncGemUi()
            }

            result
        }
        geminiClient.onSetupSuccess = { workingModel ->
            SettingsActivity.saveGeminiModel(app, workingModel)
        }
        audioRecorder = AudioRecorderHelper().apply {
            useVoiceCommunicationForNoisyEnv = SettingsActivity.isNoisyEnvMode(app)
        }
        audioPlayer = AudioPlayerHelper(trackResponse = true).apply {
            onError = { message ->
                _statusMessage.value = message
                _uiState.update { AssistantState.Error(message) }
            }
        }
        geminiNano = GeminiNanoHelper(app)

        setupInternalCallbacks()
        startMemoryRefreshLoop()
    }

    /**
     * Periodically refreshes the memory context and reconnects while idle
     * to keep the session fresh and warmed up. (User request: trigger when not asking).
     */
    fun startMemoryRefreshLoop() {
        memoryRefreshJob?.cancel()
        memoryRefreshJob = viewModelScope.launch {
            while (isActive) {
                delay(15 * 60 * 1000) // Every 15 mins
                if (uiState.value == AssistantState.Connected || uiState.value == AssistantState.Idle) {
                    Log.d("Memory", "Idle memory refresh triggered (Background)")
                    // Silently refresh context
                    val (mem, pro) = loadContextAndInit()
                    initClient(mem, pro)
                    connect(requestMic = false)
                }
            }
        }
    }

    private var isMicRequestedOnSetup = false

    fun connect(requestMic: Boolean = true) {
        if (isClientInitialized && geminiClient.isConnected()) {
            if (requestMic && uiState.value != AssistantState.Listening) {
                startListeningWithFeedback()
            }
            return
        }
        
        isMicRequestedOnSetup = requestMic
        if (!isClientInitialized) {
            initClientWithCache()
        }
        
        _uiState.update { AssistantState.Connecting }
        _statusMessage.value = "Establishing setup..."
        Log.d("VM_DEBUG", ">>> connect(requestMic=$requestMic) called")

        BehaviorMemory.recordSessionStarted(app)
        geminiClient.connect()
    }

    fun disconnect() {
        cancelPlaybackDrain()
        if (::phoneExecutor.isInitialized) phoneExecutor.invalidateApprovals()
        if (isClientInitialized) {
            setupTimeoutJob?.cancel()
            try { audioRecorder.stop() } catch (_: Exception) {}
            geminiClient.disconnect()
            audioPlayer.stop()
            _uiState.update { AssistantState.Idle }
            _statusMessage.value = "Tap to start"
        }
    }


    private fun setupInternalCallbacks() {

        val gc = geminiClient
        
        // Declare variables FIRST so they can be captured by all callbacks
        currentAiResponse = ""
        currentUserInput = "🎤"
        
        gc.onConnected = connected@{
            if (geminiClient !== gc) return@connected
            val fresh = PhoneCommandExecutor(app)
            if (!gc.bindAuthorizationSession(fresh) {
                if (::phoneExecutor.isInitialized) phoneExecutor.invalidateApprovals()
                phoneExecutor = fresh
                gc.explicitCommunication = { command, recipient, body ->
                    if (geminiClient === gc && phoneExecutor === fresh)
                        fresh.executeExplicit(command,recipient,body)
                    else "BLOCKED: Manual conversation required."
                }
            }) return@connected
            Log.d("VM_DEBUG", ">>> onConnected!")
            audioPlayer.start()
            _statusMessage.value = "Establishing setup..."

            setupTimeoutJob?.cancel()
            setupTimeoutJob = viewModelScope.launch {
                delay(10000)
                if (uiState.value == AssistantState.Connecting) {
                    Log.e("MainActivityVM", "Setup timed out after 10s")
                    _statusMessage.value = "Setup timed out. Try again."
                    _uiState.update { AssistantState.Idle }
                    disconnect()
                }
            }
            
            listener?.updateConnectivity(true)
        }
        
        gc.onSetupComplete = {
            Log.d("VM_DEBUG", ">>> onSetupComplete! isMicRequested=$isMicRequestedOnSetup")
            setupTimeoutJob?.cancel()
            
            if (isMicRequestedOnSetup) {
                isMicRequestedOnSetup = false
                startListeningWithFeedback()
            } else {
                _statusMessage.value = "Ready"
                _uiState.update { AssistantState.Connected }
            }
        }
        
        gc.onDisconnected = {
            cancelPlaybackDrain()
            if (::phoneExecutor.isInitialized) phoneExecutor.invalidateApprovals()
            Log.d("VM_DEBUG", ">>> onDisconnected!")
            // SAVE ON DISCONNECT - backup save
            if (currentAiResponse.isNotBlank() || currentUserInput != "🎤") {
                Log.d("VM_DEBUG", "    Saving on disconnect...")
                VoiceHistory.add(app, currentUserInput, currentAiResponse.trim())
                saveConversationMemory(currentUserInput, currentAiResponse)
                currentAiResponse = ""
                currentUserInput = "🎤"
            }

            setupTimeoutJob?.cancel()
            audioPlayer.stop()
            _statusMessage.value = "Disconnected"
            _uiState.update { AssistantState.Idle }
            listener?.updateConnectivity(false)
        }
        
        gc.onReconnecting = { attempt, delayMs ->
            cancelPlaybackDrain()
            audioPlayer.stop()
            if (::phoneExecutor.isInitialized) phoneExecutor.invalidateApprovals()
            Log.d("VM_DEBUG", ">>> onReconnecting! attempt=$attempt")
            _statusMessage.value = "Reconnecting... ($attempt/5)"
            _uiState.update { AssistantState.Connecting }
        }

        gc.onError = { message ->
            setupTimeoutJob?.cancel()
            Log.e("MainActivityVM", "Voice provider error received")
            _statusMessage.value = if (message == GeminiLiveClient.ERROR_API_KEY_REQUIRED) {
                app.getString(R.string.please_add_api_key)
            } else {
                ErrorUtils.toUserMessage(app, message)
            }
            _uiState.update { AssistantState.Error(message) }
            if (message.contains("Invalid API key") || message.contains("not found")) {
                disconnect()
            }
        }

        gc.onAudioChunk = { base64 -> playAudioChunk(base64) }
        gc.onAudioBytes = { bytes -> playAudioBytes(bytes) }

        gc.onTranscript = { text -> 
            Log.d("VM_DEBUG", ">>> onTranscript: ${text.take(50)}...")
            currentAiResponse += text
            _transcript.value = text 
        }
        gc.onInputTranscript = { text ->
            if (text.isNotBlank()) {
                currentUserInput = text
                UserUtteranceContext.set(text)
                com.example.voicebrainlive.commands.ChatUiBridge.notifyUser(text)
                scheduleVoiceFastPath(text)
            }
        }

        gc.onTaskStarted = {
            Log.d("VM_DEBUG", ">>> onTaskStarted!")
            _statusMessage.value = "Processing..."
            _uiState.update { AssistantState.Processing }
        }

        gc.onTurnComplete = {
            Log.d("VM_DEBUG", ">>> onTurnComplete! response len=${currentAiResponse.length}")
            val assistantText = currentAiResponse.trim()
            if (assistantText.isNotBlank()) {
                com.example.voicebrainlive.commands.ChatUiBridge.notifyAssistant(assistantText)
            }
            VoiceHistory.add(app, currentUserInput, assistantText)
            saveConversationMemory(currentUserInput, assistantText)
            currentAiResponse = ""
            currentUserInput = "🎤"
            onTurnCompleteOrInterrupted()
            _statusMessage.value = "Listening..."
        }
        
        gc.onInterrupted = {
            cancelPlaybackDrain()
            Log.d("VM_DEBUG", ">>> onInterrupted!")
            if (currentAiResponse.isNotBlank()) {
                VoiceHistory.add(app, currentUserInput, currentAiResponse.trim() + " (Interrupted)")
                saveConversationMemory(currentUserInput, currentAiResponse.trim() + " (Interrupted)")
                currentAiResponse = ""
                currentUserInput = "🎤"
            }
            audioPlayer.clearQueue()
            AudioFocusHelper.abandon(app, audioPlayer)
            isFirstAudioChunkOfTurn = true
            _statusMessage.value = "Listening..."
            _uiState.update { AssistantState.Listening }
        }

        audioRecorder.onAudioChunk = { base64 ->
            val active = audioRecorder.isRecording() && geminiClient === gc && gc.isConnected() &&
                _uiState.value in listOf(AssistantState.Listening, AssistantState.Processing, AssistantState.Speaking)
            if (com.example.voicebrainlive.voice.VoiceInputPolicy.mayForward(
                    active, false, _uiState.value == AssistantState.Speaking || audioPlayer.isActuallySpeaking(),
                    listener?.isTtsSpeaking() == true,
                    com.example.voicebrainlive.voice.VoiceInteractionPreferences.interruptionEnabled(app))) {
                gc.sendAudioChunk(base64)
            }
        }
    }

    private fun saveConversationMemory(userText: String, assistantText: String) {
        val cleanUser = userText.trim()
        val cleanAssistant = assistantText.trim()
        if (cleanUser == "🎤" && cleanAssistant.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            if (cleanUser.isNotBlank() && cleanUser != "🎤") {
                SimpleConversationStorage.insert(app, currentSessionId, "user", cleanUser)
            }
            if (cleanAssistant.isNotBlank()) {
                SimpleConversationStorage.insert(app, currentSessionId, "model", cleanAssistant)
            }
        }
    }


    fun startListeningWithFeedback() {
        if (_uiState.value == AssistantState.Listening) return
        
        _statusMessage.value = "Listening..."
        _uiState.update { AssistantState.Listening }

        try {
            val vibrator = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                val vibratorManager = app.getSystemService(android.content.Context.VIBRATOR_MANAGER_SERVICE) as android.os.VibratorManager
                vibratorManager.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                app.getSystemService(android.content.Context.VIBRATOR_SERVICE) as android.os.Vibrator
            }

            if (vibrator.hasVibrator()) {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                    vibrator.vibrate(android.os.VibrationEffect.createOneShot(50, android.os.VibrationEffect.DEFAULT_AMPLITUDE))
                } else {
                    @Suppress("DEPRECATION")
                    vibrator.vibrate(50)
                }
            }
            
            val toneGen = android.media.ToneGenerator(android.media.AudioManager.STREAM_MUSIC, 100)
            toneGen.startTone(android.media.ToneGenerator.TONE_PROP_BEEP, 150)

            viewModelScope.launch {
                delay(160)
                toneGen.release()
                startAudioRecorder()
            }
        } catch (e: Exception) {
            Log.e("MainActivityVM", "Feedback/Mic error", e)
            startAudioRecorder()
        }
    }

    fun stopListening() {
        if (_uiState.value != AssistantState.Listening && _uiState.value != AssistantState.Speaking) return
        cancelPlaybackDrain()
        
        try {
            audioRecorder.stop()
            audioPlayer.stop()
            _statusMessage.value = "Ready"
            _uiState.update { AssistantState.Connected }
        } catch (e: Exception) {
            Log.e("MainActivityVM", "stopListening", e)
        }
    }

    fun startAudioRecorder() {
        Log.d("VM_DEBUG", ">>> startAudioRecorder()")
        viewModelScope.launch(Dispatchers.IO) {
            try {
                audioRecorder.start(viewModelScope)
            } catch (e: Exception) {
                Log.e("MainActivityVM", "Mic start: ${e.message}")
                _uiState.update { AssistantState.Error(e.message ?: "Mic Error") }
            }
        }
    }


    fun playAudioChunk(base64: String) {
        // This is called directly by the current provider callback, before UI/decoding.
        val player = audioPlayer
        val producer = if (!FocusMode.isActive(app)) player.captureStartedProducer() else null
        if (producer == null) return
        if (!FocusMode.isActive(app)) {
            if (!preparePlaybackTurn(player)) return
            try { player.playBase64(producer, base64) } catch (e: Exception) { Log.e("MainActivityVM", "playBase64", e) }
        }
    }


    fun playAudioBytes(bytes: ByteArray) {
        val player = audioPlayer
        val producer = if (!FocusMode.isActive(app)) player.captureStartedProducer() else null
        if (producer == null) return
        if (!FocusMode.isActive(app)) {
            if (!preparePlaybackTurn(player)) return
            try { player.playRaw(producer, bytes) } catch (e: Exception) { Log.e("MainActivityVM", "playRaw", e) }
        }
    }


    fun onTurnCompleteOrInterrupted() {
        val player = audioPlayer
        player.finishResponse()
        playbackDrainLease.replace { token ->
            playbackDrainJob?.cancel()
            playbackDrainJob = viewModelScope.launch(Dispatchers.IO) {
                var timeout = 0
                while (player.isActuallySpeaking() && timeout < 25000) {
                    kotlinx.coroutines.delay(100)
                    timeout += 100
                }
                // Approximate native drain allowance, not measured audible completion.
                kotlinx.coroutines.delay(300)
                playbackDrainLease.withCurrent(token) {
                    AudioFocusHelper.abandon(app, player)
                    isFirstAudioChunkOfTurn = true
                    focusUnavailableForTurn = false
                    _uiState.update { AssistantState.Listening }
                }
            }
        }
    }

    private fun preparePlaybackTurn(player: AudioPlayerHelper): Boolean {
        var allowed = false
        playbackDrainLease.replace {
            playbackDrainJob?.cancel()
            playbackDrainJob = null
            if (focusUnavailableForTurn) return@replace
            if (isFirstAudioChunkOfTurn) {
                if (!AudioFocusHelper.requestForSpeech(app, player)) {
                    Log.w("MainActivityVM", "AudioFocus not granted; continuing audio playback")
                }
                isFirstAudioChunkOfTurn = false
            }
            _uiState.update { AssistantState.Speaking }
            allowed = true
        }
        return allowed
    }

    private fun cancelPlaybackDrain() {
        val player = if (::audioPlayer.isInitialized) audioPlayer else null
        playbackDrainLease.revoke {
            playbackDrainJob?.cancel()
            playbackDrainJob = null
            if (player != null) AudioFocusHelper.abandon(app, player)
            isFirstAudioChunkOfTurn = true
            focusUnavailableForTurn = false
        }
    }


    fun summarizeOnDisconnect() {
        viewModelScope.launch {
            val apiKey = SettingsActivity.getGeminiApiKey(app)
            SummarizeSessionUseCase(app).invoke(apiKey)
        }
    }


    fun onSpeakOfflineResponse(text: String) {
        listener?.onSpeakOfflineResponse(text)
    }


    fun triggerVisionCapture() {
        listener?.onCaptureVisionFrame()
    }


    fun clearCallbacks() {
        cancelPlaybackDrain()
        listener = null
        // First-run navigation can destroy the activity before audio initialization.
        if (::audioRecorder.isInitialized) {
            audioRecorder.onAudioChunk = null
            audioRecorder.onError = null
        }
    }


    override fun onCleared() {
        cancelPlaybackDrain()
        if (::phoneExecutor.isInitialized) phoneExecutor.invalidateApprovals()
        super.onCleared()
        clearCallbacks()
        memoryRefreshJob?.cancel()
        voiceFastPathJob?.cancel()
        try {
            if (::audioRecorder.isInitialized) audioRecorder.stop()
            if (::audioPlayer.isInitialized) audioPlayer.stop()
            if (::geminiClient.isInitialized) geminiClient.disconnect()
        } catch (e: Exception) {
            Log.e("MainActivityVM", "onCleared", e)
        }
    }

    interface MainActivityViewModelListener {
        fun onSpeakOfflineResponse(text: String)
        fun onSyncGemUi()
        fun onCaptureVisionFrame()
        fun updateConnectivity(connected: Boolean)
        fun isTtsSpeaking(): Boolean
    }
}
