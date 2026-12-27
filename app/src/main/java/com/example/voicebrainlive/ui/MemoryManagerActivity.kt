package com.example.voicebrainlive.ui

import android.app.AlertDialog
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.voicebrainlive.R
import com.example.voicebrainlive.databinding.ActivityMemoryManagerBinding
import com.example.voicebrainlive.learning.IntentPatternLearner
import com.example.voicebrainlive.learning.PersonalClassifier
import com.example.voicebrainlive.memory.NoteRepository
import com.example.voicebrainlive.memory.PersistentFactsStorage
import com.example.voicebrainlive.memory.PortableMemoryBackup
import com.example.voicebrainlive.memory.VoiceBrainDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MemoryManagerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMemoryManagerBinding
    private lateinit var adapter: MemoryAdapter

    private val masterList = mutableListOf<UnifiedMemoryItem>()
    private var selectedCategory: MemoryCategory? = null
    private var currentSearchQuery: String = ""

    private val exportBackupLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        uri ?: return@registerForActivityResult
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val json = PortableMemoryBackup.exportJson(this@MemoryManagerActivity)
                contentResolver.openOutputStream(uri)?.use { it.write(json.toByteArray(Charsets.UTF_8)) }
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MemoryManagerActivity, "Backup သိမ်းဆည်းပြီးပါပြီ", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MemoryManagerActivity, "Backup မအောင်မြင်ပါ: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private val importBackupLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri ?: return@registerForActivityResult
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val raw = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                    ?: error("Empty file")
                val summary = PortableMemoryBackup.importJson(this@MemoryManagerActivity, raw, replaceExisting = false)
                withContext(Dispatchers.Main) {
                    Toast.makeText(
                        this@MemoryManagerActivity,
                        "Restore ပြီးပါပြီ (Facts ${summary.factsRestored}, Notes ${summary.notesRestored}, Routines ${summary.routinesRestored})",
                        Toast.LENGTH_LONG
                    ).show()
                    loadAllMemories()
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MemoryManagerActivity, "Restore မအောင်မြင်ပါ: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMemoryManagerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.toolbar.setNavigationOnClickListener {
            finish()
        }
        setupBackupMenu()
        binding.trainPersonalModel.setOnClickListener { showTraining() }

        adapter = MemoryAdapter(
            onEditClick = { item -> showEditMemoryDialog(item) },
            onDeleteClick = { item -> showDeleteConfirmationDialog(item) }
        )

        binding.recyclerView.layoutManager = LinearLayoutManager(this)
        binding.recyclerView.adapter = adapter

        setupViewModeSwitcher()
        setupNeuralBrainInteraction()
        setupSearchAndFilters()
        setupAddButton()

        loadAllMemories()
    }

    private fun showTraining() {
        if (!IntentPatternLearner.enabled(this)) {
            Toast.makeText(this, "Settings မှာ အမိန့်စကား သင်ယူမှုကို ဖွင့်ပေးပါ", Toast.LENGTH_LONG).show()
            return
        }
        val input = EditText(this).apply {
            hint = "ဥပမာ • အားလက်ကျန် ဘယ်လောက်ရှိလဲ"
            setSingleLine()
            filters = arrayOf(android.text.InputFilter.LengthFilter(60))
        }
        val labels = PersonalClassifier.Label.entries
        var pickedPackage: String? = null
        val pickApp = android.widget.Button(this).apply {
            visibility = View.GONE
            text = "App ရွေးပါ"
            setOnClickListener {
                isEnabled = false
                lifecycleScope.launch {
                    val apps = withContext(Dispatchers.IO) {
                        val intent = android.content.Intent(android.content.Intent.ACTION_MAIN)
                            .addCategory(android.content.Intent.CATEGORY_LAUNCHER)
                        @Suppress("DEPRECATION")
                        packageManager.queryIntentActivities(intent, 0)
                            .map { it.loadLabel(packageManager).toString() to it.activityInfo.packageName }
                            .filter { it.second != packageName }
                            .distinctBy { it.second }.sortedBy { it.first.lowercase() }
                    }
                    isEnabled = true
                    if (!isAttachedToWindow) return@launch
                    AlertDialog.Builder(this@MemoryManagerActivity).setTitle("App ရွေးပါ")
                        .setItems(apps.map { "${it.first}\n${it.second}" }.toTypedArray()) { _, index ->
                            pickedPackage = apps[index].second
                            text = apps[index].first
                        }.show()
                }
            }
        }
        val choice = android.widget.Spinner(this).apply {
            adapter = android.widget.ArrayAdapter(this@MemoryManagerActivity,
                android.R.layout.simple_spinner_dropdown_item, labels.map { it.title })
            onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
                override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                    val label = labels[position]
                    pickApp.visibility = if (label == PersonalClassifier.Label.APP) View.VISIBLE else View.GONE
                    input.hint = if (label.exactOnly) "ခိုင်းချင်တဲ့ စကားအတိအကျ" else "မေးနေကျ စကားတစ်ခု"
                }
            }
        }
        val preview = TextView(this).apply { visibility = View.GONE }
        val form = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, 0)
            addView(TextView(context).apply {
                text = "နမူနာကို ဖုန်းမှာ သင်ပေးပါ။ မေးခွန်းနမူနာကို Gemini Live မှာလည်း သုံးနိုင်ပါတယ်။"
            })
            addView(choice)
            addView(pickApp)
            addView(input)
            addView(android.widget.Button(context).apply {
                text = "မလုပ်ဆောင်ဘဲ စမ်းကြည့်မယ်"
                setOnClickListener {
                    val phrase = input.text.toString().trim()
                    lifecycleScope.launch {
                        val message = withContext(Dispatchers.Default) {
                            val model = PersonalClassifier.train(applicationContext)
                            val exact = model?.examples?.find { it.text.equals(phrase, true) }
                            val label = exact?.label ?: model?.recognize(phrase)
                            when {
                                label == null -> "မသေချာသေးပါ။ နမူနာ ထပ်သင်ပေးပါ။"
                                exact != null -> "သင်ထားတဲ့စကား • ${label.title} ${exact.target.removePrefix("package:")}"
                                label.exactOnly -> "ဆင်တူပါတယ် • ${label.title}။ စကားအတိအကျ လိုပါတယ်။"
                                else -> "ခန့်မှန်းချက် • ${label.title}"
                            }
                        }
                        if (input.text.toString().trim() == phrase) {
                            preview.text = message
                            preview.visibility = View.VISIBLE
                        }
                    }
                }
            })
            addView(preview)
        }
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { preview.visibility = View.GONE }
            override fun afterTextChanged(s: Editable?) = Unit
        })
        val dialog = AlertDialog.Builder(this).setTitle("ကိုယ်ပိုင် AI")
            .setView(android.widget.ScrollView(this).apply { addView(form) })
            .setPositiveButton("သင်ပေးမယ်", null)
            .setNeutralButton("ပြန်လေ့ကျင့်မယ်") { _, _ -> trainModel(null) }
            .setNegativeButton("ပယ်ဖျက်", null).show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val phrase = input.text.toString().trim()
            val label = labels[choice.selectedItemPosition]
            if (!PersonalClassifier.valid(phrase, label)) {
                input.error = "နံပါတ်မပါတဲ့ စာလုံး ၄ လုံးနဲ့အထက် ရေးပေးပါ"
                return@setOnClickListener
            }
            val target = if (label == PersonalClassifier.Label.APP) {
                val pkg = pickedPackage ?: run { pickApp.performClick(); return@setOnClickListener }
                "package:$pkg"
            } else ""
            val sample = PersonalClassifier.Sample(phrase, label, target)
            dialog.dismiss()
            val detail = if (label.exactOnly) "${target.removePrefix("package:")}\nဒီစကား အတိအကျပြောရင် လုပ်ဆောင်ပါမယ်။\n" else ""
            AlertDialog.Builder(this).setTitle(sample.label.title)
                .setMessage("${detail}“$phrase” အတွက် အရင်အဓိပ္ပာယ်ရှိရင် အစားထိုးပါမယ်။".trim())
                .setPositiveButton("အတည်ပြု") { _, _ -> trainModel(sample) }
                .setNegativeButton("ပယ်ဖျက်", null).show()
        }
    }

    private fun trainModel(sample: PersonalClassifier.Sample?) {
        binding.trainPersonalModel.isEnabled = false
        lifecycleScope.launch {
            val model = withContext(Dispatchers.Default) {
                if (sample != null) IntentPatternLearner.recordPattern(applicationContext,
                    sample.text, sample.label.tool, sample.target, confirmedByUser = true)
                PersonalClassifier.train(applicationContext, force = true)
            }
            binding.trainPersonalModel.isEnabled = true
            val report = when {
                sample != null && model?.examples?.contains(sample) != true -> "နမူနာ မသိမ်းနိုင်ပါ"
                model == null -> "သင်ပေးဖို့ နမူနာတစ်ခု အရင်ထည့်ပါ"
                else -> "ကိုယ်ပိုင်နမူနာ ${model.examples.size} ခုနဲ့ လေ့ကျင့်ပြီးပါပြီ"
            }
            Toast.makeText(this@MemoryManagerActivity, report, Toast.LENGTH_LONG).show()
            loadAllMemories()
        }
    }

    private fun setupBackupMenu() {
        val menu = binding.toolbar.menu
        menu.add(0, 1001, 0, "Backup ထုတ်မည် (Export JSON)")
        menu.add(0, 1002, 1, "Backup ပြန်သွင်းမည် (Import JSON)")
        binding.toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1001 -> {
                    exportBackupLauncher.launch("voicebrain_memory_backup.json")
                    true
                }
                1002 -> {
                    importBackupLauncher.launch(arrayOf("application/json", "*/*"))
                    true
                }
                else -> false
            }
        }
    }

    private fun setupViewModeSwitcher() {
        binding.btnModeNeural.setOnClickListener {
            binding.containerNeuralBrain.visibility = View.VISIBLE
            binding.containerDetailedList.visibility = View.GONE
            binding.btnModeNeural.setBackgroundResource(R.drawable.bg_gem)
            binding.btnModeNeural.setTextColor(android.graphics.Color.WHITE)
            binding.btnModeNeural.typeface = android.graphics.Typeface.DEFAULT_BOLD
            binding.btnModeList.setBackgroundColor(android.graphics.Color.TRANSPARENT)
            binding.btnModeList.setTextColor(android.graphics.Color.parseColor("#94A3B8"))
            binding.btnModeList.typeface = android.graphics.Typeface.DEFAULT
        }

        binding.btnModeList.setOnClickListener {
            binding.containerNeuralBrain.visibility = View.GONE
            binding.containerDetailedList.visibility = View.VISIBLE
            binding.btnModeList.setBackgroundResource(R.drawable.bg_gem)
            binding.btnModeList.setTextColor(android.graphics.Color.WHITE)
            binding.btnModeList.typeface = android.graphics.Typeface.DEFAULT_BOLD
            binding.btnModeNeural.setBackgroundColor(android.graphics.Color.TRANSPARENT)
            binding.btnModeNeural.setTextColor(android.graphics.Color.parseColor("#94A3B8"))
            binding.btnModeNeural.typeface = android.graphics.Typeface.DEFAULT
        }
    }

    private fun setupNeuralBrainInteraction() {
        binding.neuralBrainView.onNodeClickListener = { item ->
            showSelectedNodeCard(item)
        }

        binding.btnCloseSelectedCard.setOnClickListener {
            binding.cardSelectedNode.visibility = View.GONE
            binding.neuralBrainView.selectMemory(null)
        }
    }

    private fun showSelectedNodeCard(item: UnifiedMemoryItem) {
        binding.cardSelectedNode.visibility = View.VISIBLE
        binding.tvSelectedNodeTitle.text = item.title
        binding.tvSelectedNodeContent.text = item.content

        val (catName, catBg) = when (item.category) {
            MemoryCategory.FACT -> Pair("📌 အချက်အလက် (Fact)", "#0284C7")
            MemoryCategory.HABIT -> Pair("🧠 အလေ့အထ (Habit)", "#7C3AED")
            MemoryCategory.CONVERSATION -> Pair("💬 စကားပြောမှတ်ဉာဏ် (AI)", "#2563EB")
            MemoryCategory.NOTE -> Pair("📝 မှတ်စု (Note)", "#D97706")
        }
        binding.tvSelectedNodeCategory.text = catName
        binding.tvSelectedNodeCategory.setBackgroundColor(android.graphics.Color.parseColor(catBg))

        binding.btnEditSelectedNode.visibility = if (item.isEditable) View.VISIBLE else View.GONE
        binding.btnEditSelectedNode.setOnClickListener {
            showEditMemoryDialog(item)
        }

        binding.btnDeleteSelectedNode.setOnClickListener {
            showDeleteConfirmationDialog(item)
        }
    }

    private fun setupSearchAndFilters() {
        binding.etSearchMemory.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                currentSearchQuery = s?.toString()?.trim() ?: ""
                binding.btnClearSearch.visibility = if (currentSearchQuery.isNotEmpty()) View.VISIBLE else View.GONE
                applyFilters()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        binding.btnClearSearch.setOnClickListener {
            binding.etSearchMemory.text.clear()
        }

        binding.chipGroupCategory.setOnCheckedChangeListener { _, checkedId ->
            selectedCategory = when (checkedId) {
                R.id.chipFacts -> MemoryCategory.FACT
                R.id.chipHabits -> MemoryCategory.HABIT
                R.id.chipConversations -> MemoryCategory.CONVERSATION
                R.id.chipNotes -> MemoryCategory.NOTE
                else -> null // All
            }
            applyFilters()
        }
    }

    private fun setupAddButton() {
        binding.fabAddMemory.setOnClickListener {
            showAddMemoryDialog()
        }
    }

    private fun loadAllMemories() {
        lifecycleScope.launch(Dispatchers.IO) {
            val items = mutableListOf<UnifiedMemoryItem>()

            // 1. Load Persistent Facts
            try {
                val facts = PersistentFactsStorage.getAllFacts(this@MemoryManagerActivity)
                facts.forEach { (key, value) ->
                    items.add(
                        UnifiedMemoryItem(
                            id = "fact_$key",
                            category = MemoryCategory.FACT,
                            title = key,
                            content = value,
                            timestamp = 0L,
                            rawKey = key,
                            isEditable = true,
                            source = "Persistent facts",
                            confidencePercent = 100,
                            expiryAt = null
                        )
                    )
                }
            } catch (e: Exception) {
                android.util.Log.e("MemoryManager", "Error loading facts", e)
            }

            // 2. Load Learned Habits / Intent Patterns
            try {
                val patterns = IntentPatternLearner.getAllPatterns(this@MemoryManagerActivity)
                patterns.forEach { pattern ->
                    val desc = if (pattern.lastTarget.isNotBlank()) {
                        "လုပ်ဆောင်ချက်: ${pattern.commandType} (${pattern.lastTarget})"
                    } else {
                        "လုပ်ဆောင်ချက်: ${pattern.commandType}"
                    }
                    items.add(
                        UnifiedMemoryItem(
                            id = "habit_${pattern.phrase}",
                            category = MemoryCategory.HABIT,
                            title = "\"${pattern.phrase}\"",
                            content = "$desc • ${pattern.hits} ကြိမ် • " + if (pattern.confirmed) "အတည်ပြုပြီး" else "ပြန်စစ်ရန်",
                            rawKey = pattern.phrase,
                            shortcut = pattern,
                            isEditable = !pattern.confirmed && pattern.commandType != "run_macro" &&
                                IntentPatternLearner.supportsShortcut(pattern.commandType),
                            source = "Learned intent",
                            confidencePercent = pattern.confidence,
                            expiryAt = null
                        )
                    )
                }
            } catch (e: Exception) {
                android.util.Log.e("MemoryManager", "Error loading habits", e)
            }

            // 3. Load Conversation AI Embeddings
            try {
                val db = VoiceBrainDatabase.getInstance(this@MemoryManagerActivity)
                val dao = db.conversationEmbeddingDao()
                val embeddings = dao.getAll().sortedByDescending { it.timestamp }
                embeddings.forEach { emb ->
                    items.add(
                        UnifiedMemoryItem(
                            id = "emb_${emb.id}",
                            category = MemoryCategory.CONVERSATION,
                            title = "စကားပြောမှတ်ဉာဏ် #${emb.id}",
                            content = emb.text,
                            timestamp = emb.timestamp,
                            rawKey = emb.id.toString(),
                            isEditable = false,
                            source = "Conversation embedding",
                            confidencePercent = null,
                            expiryAt = emb.timestamp + 90L * 24L * 60L * 60L * 1000L
                        )
                    )
                }
            } catch (e: Exception) {
                android.util.Log.e("MemoryManager", "Error loading conversation embeddings", e)
            }

            // 4. Load Voice Notes
            try {
                val noteRepo = NoteRepository(this@MemoryManagerActivity)
                val notes = noteRepo.getAllNotes()
                notes.forEach { note ->
                    items.add(
                        UnifiedMemoryItem(
                            id = "note_${note.id}",
                            category = MemoryCategory.NOTE,
                            title = note.title.ifBlank { "အမြန်မှတ်စု" },
                            content = note.content,
                            timestamp = note.timestamp,
                            rawKey = note.id.toString(),
                            isEditable = true,
                            source = "Voice note",
                            confidencePercent = 100,
                            expiryAt = null
                        )
                    )
                }
            } catch (e: Exception) {
                android.util.Log.e("MemoryManager", "Error loading notes", e)
            }

            withContext(Dispatchers.Main) {
                masterList.clear()
                masterList.addAll(items)
                applyFilters()
            }
        }
    }

    private fun applyFilters() {
        val filtered = masterList.filter { item ->
            val matchCategory = selectedCategory == null || item.category == selectedCategory
            val matchSearch = if (currentSearchQuery.isBlank()) true else {
                item.title.contains(currentSearchQuery, ignoreCase = true) ||
                item.content.contains(currentSearchQuery, ignoreCase = true)
            }
            matchCategory && matchSearch
        }

        binding.tvMemoryCount.text = "စုစုပေါင်း မှတ်ဉာဏ် ${filtered.size} ခု တွေ့ရှိသည်"
        binding.neuralBrainView.setMemories(filtered)
        binding.cardSelectedNode.visibility = View.GONE

        if (filtered.isEmpty()) {
            binding.tvEmptyState.visibility = View.VISIBLE
            binding.recyclerView.visibility = View.GONE
            if (currentSearchQuery.isNotBlank()) {
                binding.tvEmptyState.text = "\"$currentSearchQuery\" နှင့် ကိုက်ညီသော မှတ်ဉာဏ် မတွေ့ပါ။"
            } else {
                binding.tvEmptyState.text = "ဤကဏ္ဍတွင် မှတ်ဉာဏ် မရှိသေးပါ။\n+ ခလုတ်ကို နှိပ်၍ အချက်အလက်အသစ် ထည့်သွင်းနိုင်ပါသည်။"
            }
        } else {
            binding.tvEmptyState.visibility = View.GONE
            binding.recyclerView.visibility = View.VISIBLE
        }

        adapter.submitList(filtered)
    }

    private fun showAddMemoryDialog() {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_edit_fact, null, false)
        val etKey = dialogView.findViewById<EditText>(R.id.etFactKey)
        val etValue = dialogView.findViewById<EditText>(R.id.etFactValue)

        AlertDialog.Builder(this)
            .setTitle("အချက်အလက်အသစ် မှတ်သားရန်")
            .setView(dialogView)
            .setPositiveButton("သိမ်းမည်") { _, _ ->
                val key = etKey.text.toString().trim()
                val value = etValue.text.toString().trim()
                if (key.isNotBlank() && value.isNotBlank()) {
                    lifecycleScope.launch(Dispatchers.IO) {
                        PersistentFactsStorage.addOrUpdateFact(this@MemoryManagerActivity, key, value)
                        withContext(Dispatchers.Main) {
                            Toast.makeText(this@MemoryManagerActivity, "'$key' ကို မှတ်သားလိုက်ပါပြီ", Toast.LENGTH_SHORT).show()
                            loadAllMemories()
                        }
                    }
                } else {
                    Toast.makeText(this, "ခေါင်းစဉ်နှင့် အချက်အလက် အပြည့်အစုံ ဖြည့်ပေးပါ", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("မလုပ်တော့ပါ", null)
            .show()
    }

    private fun showEditMemoryDialog(item: UnifiedMemoryItem) {
        item.shortcut?.let { shortcut ->
            AlertDialog.Builder(this)
                .setTitle("အမိန့်စကား အတည်ပြုရန်")
                .setMessage("${item.title}\n${item.content}\n\nဒီစကားအတိုင်း ပြောရင် ဒီလုပ်ဆောင်ချက်ကို အမြန်သုံးပါမယ်။ အတည်ပြုထားတဲ့ စကားနဲ့ လုပ်ဆောင်ချက်ကို နောက်စကားဝိုင်းမှာ Gemini ဆီ ပို့နိုင်ပါတယ်။")
                .setPositiveButton("အတည်ပြုမယ်") { _, _ ->
                    lifecycleScope.launch {
                        val ok = withContext(Dispatchers.IO) {
                            IntentPatternLearner.approveReviewed(this@MemoryManagerActivity, shortcut)
                        }
                        Toast.makeText(this@MemoryManagerActivity, if (ok) "အတည်ပြုပြီးပါပြီ" else "သင်ယူမှု ဖွင့်ထားပြီး အချက်အလက် မှန်မမှန် ပြန်စစ်ပါ", Toast.LENGTH_SHORT).show()
                        loadAllMemories()
                    }
                }.setNegativeButton("ပယ်ဖျက်မယ်", null).show()
            return
        }
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_edit_fact, null, false)
        val etKey = dialogView.findViewById<EditText>(R.id.etFactKey)
        val etValue = dialogView.findViewById<EditText>(R.id.etFactValue)

        etKey.setText(item.title)
        etValue.setText(item.content)

        if (item.category == MemoryCategory.FACT) {
            etKey.isEnabled = false // Keep key stable or allow value editing
        }

        AlertDialog.Builder(this)
            .setTitle("မှတ်ဉာဏ် ပြင်ဆင်ရန်")
            .setView(dialogView)
            .setPositiveButton("ပြင်ဆင်မည်") { _, _ ->
                val newKey = etKey.text.toString().trim()
                val newValue = etValue.text.toString().trim()
                if (newKey.isNotBlank() && newValue.isNotBlank()) {
                    lifecycleScope.launch(Dispatchers.IO) {
                        when (item.category) {
                            MemoryCategory.FACT -> {
                                val originalKey = item.rawKey ?: item.title
                                PersistentFactsStorage.addOrUpdateFact(this@MemoryManagerActivity, originalKey, newValue)
                            }
                            MemoryCategory.NOTE -> {
                                val noteId = item.rawKey?.toLongOrNull()
                                if (noteId != null) {
                                    val noteRepo = NoteRepository(this@MemoryManagerActivity)
                                    noteRepo.updateNote(noteId, newKey, newValue)
                                }
                            }
                            else -> {}
                        }
                        withContext(Dispatchers.Main) {
                            Toast.makeText(this@MemoryManagerActivity, "ပြင်ဆင်ပြီးပါပြီ", Toast.LENGTH_SHORT).show()
                            loadAllMemories()
                        }
                    }
                }
            }
            .setNegativeButton("မလုပ်တော့ပါ", null)
            .show()
    }

    private fun showDeleteConfirmationDialog(item: UnifiedMemoryItem) {
        AlertDialog.Builder(this)
            .setTitle("မှတ်ဉာဏ် ဖျက်ရန် အတည်ပြုပါ")
            .setMessage("\"${item.title}\" ကို ဖျက်ရန် သေချာပါသလား?")
            .setPositiveButton("ဖျက်မည်") { _, _ ->
                lifecycleScope.launch(Dispatchers.IO) {
                    when (item.category) {
                        MemoryCategory.FACT -> {
                            val key = item.rawKey ?: item.title
                            PersistentFactsStorage.deleteFact(this@MemoryManagerActivity, key)
                        }
                        MemoryCategory.HABIT -> {
                            val phrase = item.rawKey ?: item.title.trim('"')
                            IntentPatternLearner.deletePattern(this@MemoryManagerActivity, phrase)
                        }
                        MemoryCategory.CONVERSATION -> {
                            val id = item.rawKey?.toLongOrNull()
                            if (id != null) {
                                val db = VoiceBrainDatabase.getInstance(this@MemoryManagerActivity)
                                db.conversationEmbeddingDao().deleteById(id)
                            }
                        }
                        MemoryCategory.NOTE -> {
                            val noteId = item.rawKey?.toLongOrNull()
                            if (noteId != null) {
                                val noteRepo = NoteRepository(this@MemoryManagerActivity)
                                noteRepo.deleteNote(noteId)
                            }
                        }
                    }
                    withContext(Dispatchers.Main) {
                        Toast.makeText(this@MemoryManagerActivity, "ဖျက်ပြီးပါပြီ", Toast.LENGTH_SHORT).show()
                        loadAllMemories()
                    }
                }
            }
            .setNegativeButton("မလုပ်တော့ပါ", null)
            .show()
    }
}

