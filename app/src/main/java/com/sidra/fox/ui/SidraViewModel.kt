package com.sidra.fox.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.sidra.fox.SidraApplication
import com.sidra.fox.data.ChatMessage
import com.sidra.fox.data.KnowledgeEntity
import com.sidra.fox.data.TranslationClient
import com.sidra.fox.data.UserSettings
import com.sidra.fox.data.SidraState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max

class SidraViewModel(app: Application) : AndroidViewModel(app) {
    private val repo = (app as SidraApplication).repository
    private val _state = MutableStateFlow(SidraState())
    val state: StateFlow<SidraState> = _state.asStateFlow()
    private var knowledge: List<KnowledgeEntity> = emptyList()
    private var exactKnowledge: Map<String, KnowledgeEntity> = emptyMap()
    private var tokenKnowledge: Map<String, List<KnowledgeEntity>> = emptyMap()
    private var questionTokens: Map<Long, Set<String>> = emptyMap()
    private var pendingCorrection: String? = null
    private val knowledgeReady = CompletableDeferred<Unit>()

    init {
        viewModelScope.launch {
            combine(repo.messages, repo.settings, repo.stats, repo.knowledgeCount) { messages, settings, stats, count ->
                SidraState(
                    messages = messages.map {
                        ChatMessage(it.id, it.sender, it.text, it.timestamp, it.pinned, it.feedback)
                    },
                    settings = settings,
                    stats = stats.copy(knowledgeCount = count),
                    searchQuery = _state.value.searchQuery,
                    busy = _state.value.busy,
                    toast = _state.value.toast
                )
            }.collect { _state.value = it }
        }
        viewModelScope.launch {
            try {
                runCatching { repo.seedBuiltInKnowledge() }
                knowledge = repo.allKnowledge()
                rebuildKnowledgeIndex()
            } finally {
                knowledgeReady.complete(Unit)
            }
        }
    }

    fun setSearch(value: String) { _state.value = _state.value.copy(searchQuery = value) }
    fun clearToast() { _state.value = _state.value.copy(toast = null) }
    private fun notify(text: String) { _state.value = _state.value.copy(toast = text) }

    fun sendMessage(raw: String) {
        val text = raw.trim()
        if (text.isEmpty()) return
        viewModelScope.launch {
            repo.addMessage("user", text)
            repo.updateStats(questionDelta = 1)
            _state.value = _state.value.copy(busy = true)
            val reply = buildReply(text)
            repo.addMessage("bot", reply)
            _state.value = _state.value.copy(busy = false)
        }
    }

    private suspend fun buildReply(input: String): String {
        knowledgeReady.await()
        val norm = repo.normalize(input)
        pendingCorrection?.let { pending ->
            if (pending.startsWith("GAME:")) {
                val expected = pending.removePrefix("GAME:")
                pendingCorrection = null
                return if (repo.normalize(expected) == norm) {
                    repo.updateStats(xpDelta = 20, coinDelta = 10)
                    "🎉 إجابة صحيحة! حصلت على 10 عملات و20 XP."
                } else {
                    "❌ ليست الإجابة المطلوبة. الإجابة الصحيحة: $expected"
                }
            }
            if (pending.isNotBlank()) {
                repo.importText("سؤال: $pending\nجواب: $input", "تصحيح يدوي")
                knowledge = repo.allKnowledge()
                rebuildKnowledgeIndex()
                pendingCorrection = null
                repo.updateStats(xpDelta = 10, coinDelta = 5)
                return "✅ تم حفظ الإجابة الجديدة في الذاكرة."
            }
        }

        val command = norm
        if (command in listOf("مرحبا", "اهلا", "السلام عليكم", "هلا")) {
            return listOf("أهلاً بك! كيف أستطيع مساعدتك؟", "مرحباً! أنا هنا.", "وعليكم السلام ورحمة الله وبركاته.").random()
        }
        if (command.contains("نكت") || command.contains("اضحكني")) {
            return listOf("لماذا ذهب الكتاب إلى الطبيب؟ لأنه كان يعاني من مشكلة في الفصول! 📚", "مرة حاسوب دخل مطعم، طلب وجبة سريعة لأنه عنده معالجة كثيرة.").random()
        }
        if (command.contains("لغز")) {
            return "ما الشيء الذي كلما أخذت منه كبر؟ 🤔"
        }
        if (command.contains("شعر") || command.contains("قصيده")) {
            return "إذا غامرتَ في شرفٍ مرومِ\nفلا تقنعْ بما دونَ النجومِ"
        }
        if (command.contains("علمني") || command.contains("احفظ") || command.contains("سجل")) {
            pendingCorrection = input
            return "اكتب الإجابة بعد سطر جديد، وسأحفظ السؤال والجواب في الذاكرة."
        }

        if (knowledge.isEmpty()) {
            knowledge = repo.allKnowledge()
            rebuildKnowledgeIndex()
        }
        val match = bestMatch(input)
        if (match != null) {
            repo.updateStats(xpDelta = 2, coinDelta = 1)
            return match.answer
        }

        return "لم أجد إجابة مؤكدة في ذاكرتي بعد. يمكنك إضافة ملفات TXT أو PDF، أو تعليمي الإجابة الصحيحة."
    }

    private suspend fun rebuildKnowledgeIndex() {
        val items = knowledge
        val indexes = withContext(Dispatchers.Default) {
            val exact = items.associateBy { repo.normalize(it.question) }
            val tokensById = items.associate { item ->
                item.id to repo.normalize(item.question).split(' ').filter { it.length > 1 }.toSet()
            }
            val mutable = HashMap<String, MutableList<KnowledgeEntity>>()
            items.forEach { item ->
                tokensById[item.id].orEmpty().forEach { token ->
                    mutable.getOrPut(token) { mutableListOf() }.add(item)
                }
            }
            Triple(exact, mutable.mapValues { it.value.toList() }, tokensById)
        }
        exactKnowledge = indexes.first
        tokenKnowledge = indexes.second
        questionTokens = indexes.third
    }

    private fun bestMatch(input: String): KnowledgeEntity? {
        val query = repo.normalize(input)
        exactKnowledge[query]?.let { return it }
        val words = query.split(' ').filter { it.length > 1 }.toSet()
        if (words.isEmpty()) return null
        val candidates = linkedSetOf<KnowledgeEntity>()
        words.forEach { token -> tokenKnowledge[token]?.let(candidates::addAll) }
        return candidates.asSequence().mapNotNull { item ->
            val itemWords = questionTokens[item.id].orEmpty()
            val overlap = words.intersect(itemWords).size
            val union = words.size + itemWords.size - overlap
            val score = overlap.toFloat() / union.coerceAtLeast(1)
            if (score >= .25f) item to score else null
        }.maxByOrNull { it.second }?.first
    }

    fun like(message: ChatMessage) {
        viewModelScope.launch {
            repo.feedback(message.id, 1)
            repo.updateStats(likeDelta = 1, coinDelta = 2, xpDelta = 5)
            notify("👍 شكراً على التقييم")
        }
    }

    fun dislike(message: ChatMessage) {
        viewModelScope.launch {
            repo.feedback(message.id, -1)
            repo.updateStats(dislikeDelta = 1)
            pendingCorrection = state.value.messages.lastOrNull { it.sender == "user" }?.text
            notify("اكتب الإجابة الصحيحة ليتم حفظها")
        }
    }

    fun pin(message: ChatMessage) {
        viewModelScope.launch {
            repo.pinMessage(message.id, !message.pinned)
            notify(if (message.pinned) "تم إلغاء التثبيت" else "تم تثبيت الرسالة")
        }
    }

    fun clearChat() {
        viewModelScope.launch { repo.clearMessages(); notify("تم مسح المحادثة") }
    }

    fun importUri(uri: Uri, name: String) {
        viewModelScope.launch {
            runCatching { repo.importUri(uri, name) }
                .onSuccess { count ->
                    knowledge = repo.allKnowledge()
                    rebuildKnowledgeIndex()
                    notify(if (count > 0) "تمت إضافة $count زوج سؤال/جواب" else "لم يتم العثور على صيغة سؤال/جواب معروفة")
                }
                .onFailure { notify("تعذرت قراءة الملف: ${it.message ?: "خطأ غير معروف"}") }
        }
    }

    fun clearKnowledge() {
        viewModelScope.launch {
            repo.clearKnowledge()
            knowledge = emptyList()
            rebuildKnowledgeIndex()
            notify("تم مسح الذاكرة")
        }
    }

    fun updateSettings(transform: (UserSettings) -> UserSettings) {
        viewModelScope.launch { repo.updateSettings(transform) }
    }

    fun chooseTheme(theme: String) = updateSettings { it.copy(theme = theme) }
    fun setFont(font: String) = updateSettings { it.copy(font = font) }
    fun setFontSize(size: Int) = updateSettings { it.copy(fontSize = size.coerceIn(12, 22)) }
    fun setBubble(radius: Int) = updateSettings { it.copy(bubbleRadius = radius.coerceIn(8, 30)) }
    fun setMessageStyle(style: String) = updateSettings { it.copy(messageStyle = style) }
    fun setWeather(weather: String) = updateSettings { it.copy(weather = weather) }
    fun setAccent(accent: String) = updateSettings { it.copy(accent = accent) }
    fun reverseMessages() = updateSettings { it.copy(reverseMessages = !it.reverseMessages) }

    suspend fun translate(text: String): String = runCatching {
        withTimeout(15_000) {
            TranslationClient.service.translate(text).responseData?.translatedText
        } ?: "لم يرجع مزود الترجمة نصاً."
    }.getOrElse { "تعذر الاتصال بمزود الترجمة: ${it.message ?: "خطأ اتصال"}" }

    fun translateMessage(text: String) {
        viewModelScope.launch {
            _state.value = _state.value.copy(busy = true)
            val translated = translate(text)
            repo.addMessage("bot", "🌐 EN: $translated")
            _state.value = _state.value.copy(busy = false)
        }
    }

    fun startGame(type: String) {
        viewModelScope.launch {
            knowledgeReady.await()
            when (type) {
                "quiz" -> {
                    if (knowledge.isEmpty()) { knowledge = repo.allKnowledge(); rebuildKnowledgeIndex() }
                    val item = knowledge.randomOrNull()
                    if (item == null) repo.addMessage("bot", "أضف خمسة أسئلة على الأقل لبدء لعبة الأسئلة.")
                    else {
                        repo.addMessage("bot", "🎮 لعبة الأسئلة!\n\n${item.question}\n\nاكتب إجابتك.")
                        pendingCorrection = "GAME:${item.answer}"
                    }
                }
                "challenge" -> {
                    if (knowledge.isEmpty()) { knowledge = repo.allKnowledge(); rebuildKnowledgeIndex() }
                    val item = knowledge.randomOrNull()
                    if (item == null) repo.addMessage("bot", "أضف أسئلة إلى الذاكرة أولاً.")
                    else {
                        pendingCorrection = "GAME:${item.answer}"
                        repo.addMessage("bot", "⚡ تحدي السرعة! لديك عشر ثوانٍ:\n${item.question}")
                    }
                }
            }
        }
    }

    fun exportBackup(): String {
        val s = state.value
        val payload = org.json.JSONObject().apply {
            put("format", "sidra-fox-backup")
            put("version", 1)
            put("createdAt", System.currentTimeMillis())
            put("theme", s.settings.theme)
            put("font", s.settings.font)
            put("fontSize", s.settings.fontSize)
            put("messageStyle", s.settings.messageStyle)
            put("bubbleRadius", s.settings.bubbleRadius)
            put("accent", s.settings.accent)
            put("messages", org.json.JSONArray().apply {
                s.messages.forEach { m ->
                    put(org.json.JSONObject().apply {
                        put("sender", m.sender); put("text", m.text); put("timestamp", m.timestamp)
                    })
                }
            })
            put("knowledge", org.json.JSONArray().apply {
                knowledge.forEach { k ->
                    put(org.json.JSONObject().apply { put("question", k.question); put("answer", k.answer); put("source", k.source) })
                }
            })
        }
        return payload.toString(2)
    }

    fun importBackup(json: String) {
        viewModelScope.launch {
            runCatching {
                val obj = org.json.JSONObject(json)
                val messages = obj.optJSONArray("messages") ?: org.json.JSONArray()
                for (i in 0 until messages.length()) {
                    val m = messages.getJSONObject(i)
                    repo.addMessage(m.optString("sender", "bot"), m.optString("text"), m.optLong("timestamp", System.currentTimeMillis()))
                }
                val pairs = obj.optJSONArray("knowledge") ?: org.json.JSONArray()
                for (i in 0 until pairs.length()) {
                    val k = pairs.getJSONObject(i)
                    repo.importText("سؤال: ${k.optString("question")}\nجواب: ${k.optString("answer")}", k.optString("source", "backup"))
                }
                val theme = obj.optString("theme", "night")
                updateSettings {
                    it.copy(
                        theme = theme,
                        font = obj.optString("font", it.font),
                        fontSize = obj.optInt("fontSize", it.fontSize),
                        messageStyle = obj.optString("messageStyle", it.messageStyle),
                        bubbleRadius = obj.optInt("bubbleRadius", it.bubbleRadius).coerceIn(8, 30),
                        accent = obj.optString("accent", it.accent)
                    )
                }
            }.onSuccess { notify("تم استيراد النسخة الاحتياطية") }
                .onFailure { notify("ملف النسخة الاحتياطية غير صالح") }
        }
    }
}
