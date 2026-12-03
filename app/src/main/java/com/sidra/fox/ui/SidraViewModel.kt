package com.sidra.fox.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.sidra.fox.SidraApplication
import com.sidra.fox.data.AiClient
import com.sidra.fox.data.AiSettings
import com.sidra.fox.data.ChatMessage
import com.sidra.fox.data.Conversation
import com.sidra.fox.data.ConversationEntity
import com.sidra.fox.data.KnowledgeEntity
import com.sidra.fox.data.ProjectEntity
import com.sidra.fox.data.SidraProject
import com.sidra.fox.data.SidraState
import com.sidra.fox.data.UserSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import kotlin.math.max

class SidraViewModel(app: Application) : AndroidViewModel(app) {
    private val application = app as SidraApplication
    private val repo = application.repository
    private val aiClient = AiClient(app)
    private val _state = MutableStateFlow(SidraState())
    val state: StateFlow<SidraState> = _state.asStateFlow()
    private val selectedId = MutableStateFlow("default")
    private var generationJob: Job? = null
    private var draftJob: Job? = null
    private var generationInProgress = false
    private var activeGenerationConversationId: String? = null
    private var knowledge: List<KnowledgeEntity> = emptyList()
    private var exactKnowledge: Map<String, KnowledgeEntity> = emptyMap()
    private var tokenKnowledge: Map<String, List<KnowledgeEntity>> = emptyMap()
    private var questionTokens: Map<Long, Set<String>> = emptyMap()
    private var pendingCorrection: String? = null
    private val knowledgeReady = CompletableDeferred<Unit>()

    init {
        viewModelScope.launch {
            runCatching { repo.removeLegacyGamificationData() }
            repo.ensureDefaultConversation()
            repo.conversations.collect { items ->
                _state.update { it.copy(conversations = items.map(::toConversation)) }
                if (items.none { c -> c.id == selectedId.value }) {
                    val next = items.firstOrNull { !it.archived }?.id ?: items.firstOrNull()?.id
                    if (next != null) selectConversation(next)
                }
            }
        }
        viewModelScope.launch {
            selectedId.collectLatest { id ->
                repo.observeMessages(id).collect { rows ->
                    _state.update { it.copy(messages = rows.map(::toChatMessage), selectedConversationId = id) }
                }
            }
        }
        viewModelScope.launch { repo.projects.collect { list -> _state.update { it.copy(projects = list.map { SidraProject(it.id, it.title, it.createdAt) }) } } }
        viewModelScope.launch { repo.settings.collect { settings -> _state.update { it.copy(settings = settings) } } }
        viewModelScope.launch { repo.aiSettings.collect { config -> _state.update { it.copy(aiSettings = config) } } }
        viewModelScope.launch { repo.stats.collect { stats -> _state.update { it.copy(stats = stats) } } }
        viewModelScope.launch { repo.knowledgeCount.collect { count -> _state.update { it.copy(stats = it.stats.copy(knowledgeCount = count)) } } }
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

    private fun toConversation(item: ConversationEntity) = Conversation(item.id, item.title, item.createdAt, item.updatedAt, item.archived, item.pinned, item.projectId)
    private fun toChatMessage(item: com.sidra.fox.data.MessageEntity) = ChatMessage(
        item.id, item.sender, item.text, item.timestamp, item.pinned, item.feedback,
        item.conversationId, item.editedAt, item.replyToMessageId, item.attachmentUri
    )

    fun setSearch(value: String) { _state.update { it.copy(searchQuery = value) } }
    fun saveDraft(conversationId: String, value: String) {
        draftJob?.cancel()
        draftJob = viewModelScope.launch { delay(900); repo.saveDraft(conversationId, value) }
    }
    fun loadDraft(conversationId: String, onLoaded: (String) -> Unit) {
        viewModelScope.launch { onLoaded(repo.loadDraft(conversationId)) }
    }
    fun clearToast() { _state.update { it.copy(toast = null) } }
    private fun notify(text: String) { _state.update { it.copy(toast = text) } }

    fun selectConversation(id: String) {
        if (id.isBlank()) return
        if (id != selectedId.value) {
            aiClient.cancelCurrentRequest()
            generationJob?.cancel()
        }
        selectedId.value = id
        _state.update { it.copy(selectedConversationId = id, searchQuery = "", typing = false, busy = false, streamingReply = null) }
    }

    fun newConversation(projectId: String? = null) {
        viewModelScope.launch {
            aiClient.cancelCurrentRequest()
            generationJob?.cancelAndJoin()
            val id = repo.createConversation(projectId)
            selectConversation(id)
        }
    }

    fun createProject(title: String) {
        if (title.isBlank()) return
        viewModelScope.launch { repo.createProject(title); notify("تم إنشاء المشروع") }
    }

    fun deleteProject(project: SidraProject) {
        viewModelScope.launch { repo.deleteProject(project.id); notify("تم حذف المشروع مع إبقاء محادثاته") }
    }

    fun renameConversation(conversation: Conversation, title: String) {
        if (title.isBlank()) return
        viewModelScope.launch { repo.renameConversation(conversation.id, title); notify("تم تغيير اسم المحادثة") }
    }

    fun archiveConversation(conversation: Conversation) {
        viewModelScope.launch {
            repo.archiveConversation(conversation.id, !conversation.archived)
            if (conversation.id == selectedId.value && !conversation.archived) newConversation()
            notify(if (conversation.archived) "تمت استعادة المحادثة" else "تمت أرشفة المحادثة")
        }
    }

    fun pinConversation(conversation: Conversation) {
        viewModelScope.launch { repo.pinConversation(conversation.id, !conversation.pinned) }
    }

    fun deleteConversation(conversation: Conversation) {
        viewModelScope.launch {
            repo.deleteConversation(conversation.id)
            if (conversation.id == selectedId.value) newConversation()
            notify("تم حذف المحادثة")
        }
    }

    fun moveConversation(conversation: Conversation, projectId: String?) {
        viewModelScope.launch { repo.moveConversation(conversation.id, projectId); notify("تم تحديث المشروع") }
    }

    fun sendMessage(raw: String, attachmentUri: Uri? = null, replyToMessageId: Long? = null): Boolean {
        val text = raw.trim()
        if ((text.isEmpty() && attachmentUri == null) || generationInProgress || _state.value.busy || _state.value.typing || _state.value.streamingReply != null) return false
        generationInProgress = true
        val conversationId = selectedId.value
        activeGenerationConversationId = conversationId
        draftJob?.cancel()
        generationJob = viewModelScope.launch {
            try {
                repo.addMessage(conversationId, "user", text, replyToMessageId, attachmentUri?.toString())
                repo.saveDraft(conversationId, "")
                repo.updateStats(questionDelta = 1)
                _state.update { it.copy(typing = true, busy = true, streamingReply = null) }
                val startedAt = System.currentTimeMillis()
                val reply = try {
                    withTimeoutOrNull(28_000) { buildReply(conversationId, text, attachmentUri) } ?: "تأخر رد مزود الذكاء الاصطناعي. تحقق من الاتصال ومفتاح Qwen ثم أعد المحاولة."
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    "تعذر إكمال الطلب: ${error.message ?: "خطأ غير معروف"}"
                }
                val remaining = 3_000L - (System.currentTimeMillis() - startedAt)
                if (remaining > 0) delay(remaining)
                _state.update { it.copy(typing = false, streamingReply = "", busy = false) }
                revealReply(reply)
                repo.addMessage(conversationId, "bot", reply)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                notify("تعذر إرسال الرسالة: ${error.message ?: "خطأ غير معروف"}")
            } finally {
                generationInProgress = false
                activeGenerationConversationId = null
                _state.update { it.copy(typing = false, busy = false, streamingReply = null) }
            }
        }
        return true
    }

    fun stopGeneration() {
        val conversationId = activeGenerationConversationId ?: selectedId.value
        val partial = _state.value.streamingReply.orEmpty()
        aiClient.cancelCurrentRequest()
        generationJob?.cancel()
        if (partial.isNotBlank()) viewModelScope.launch { repo.addMessage(conversationId, "bot", partial) }
        _state.update { it.copy(typing = false, busy = false, streamingReply = null) }
        notify("تم إيقاف إنشاء الرد")
    }

    private suspend fun revealReply(reply: String) {
        if (reply.isEmpty()) return
        if (_state.value.settings.reduceMotion) {
            _state.update { it.copy(streamingReply = reply) }
            return
        }
        val speed = _state.value.settings.streamSpeed.coerceIn(.5f, 2f)
        val chunks = minOf(70, reply.length).coerceAtLeast(1)
        val chunkSize = (reply.length + chunks - 1) / chunks
        var end = 0
        while (end < reply.length) {
            end = (end + chunkSize).coerceAtMost(reply.length)
            if (end < reply.length && end > 0 && Character.isHighSurrogate(reply[end - 1])) end++
            _state.update { it.copy(streamingReply = reply.substring(0, end)) }
            delay((32L / speed).toLong().coerceAtLeast(8L))
        }
    }

    private suspend fun buildReply(conversationId: String, input: String, imageUri: Uri?): String {
        val norm = repo.normalize(input)
        pendingCorrection?.let { pending ->
            if (pending.startsWith("GAME:")) {
                val expected = pending.removePrefix("GAME:")
                pendingCorrection = null
                return if (repo.normalize(expected) == norm) "🎉 إجابة صحيحة! أحسنت."
                else "❌ ليست الإجابة المطلوبة. الإجابة الصحيحة: $expected"
            }
            if (pending.isNotBlank()) {
                repo.importText("سؤال: $pending\nجواب: $input", "تصحيح يدوي")
                knowledge = repo.allKnowledge()
                rebuildKnowledgeIndex()
                pendingCorrection = null
                return "✅ تم حفظ الإجابة الجديدة في الذاكرة."
            }
        }

        // Fast local intents must not wait for the first-run import of the 22k+ knowledge records.
        when {
            norm in listOf("هلو", "هلا", "مرحبا", "اهلا", "اهلين", "السلام عليكم", "سلام") ->
                return if (norm == "السلام عليكم" || norm == "سلام") "وعليكم السلام ورحمة الله وبركاته! كيف أساعدك؟"
                else listOf("هلا بيك! شلون أگدر أساعدك؟", "أهلاً! أنا سدرة، تفضل اسألني.", "يا هلا! شنو حاب تعرف؟").random()
            norm.contains("نكت") || norm.contains("اضحكني") ->
                return listOf("لماذا ذهب الكتاب إلى الطبيب؟ لأنه كان يعاني من مشكلة في الفصول! 📚", "مرة حاسوب دخل مطعم، طلب وجبة سريعة لأن عنده معالجة كثيرة.").random()
            norm.contains("لغز") -> return "ما الشيء الذي كلما أخذت منه كبر؟ 🤔"
            norm.contains("شعر") || norm.contains("قصيده") -> return "إذا غامرتَ في شرفٍ مرومِ\nفلا تقنعْ بما دونَ النجومِ"
            norm.contains("علمني") || norm.contains("احفظ") || norm.contains("سجل") -> {
                pendingCorrection = input
                return "اكتب الإجابة في رسالتك التالية، وسأحفظ السؤال والجواب في الذاكرة."
            }
        }

        val ai = repo.aiSettings.first()
        if (imageUri != null) {
            if (!ai.apiKeyConfigured) return "وصلتني الصورة. فعّل Qwen من الإعدادات وأضف مفتاح API حتى أتمكن من تحليلها."
            val history = repo.messagesForConversation(conversationId).takeLast(12).map(::toChatMessage)
            val key = repo.apiKey() ?: throw IllegalStateException("تعذر قراءة مفتاح Qwen المحفوظ. أعد إدخاله من الإعدادات.")
            return aiClient.complete(ai, key, history, input, imageUri)
        }

        // Don't hold the chat hostage while the initial bundled knowledge base is imported.
        val knowledgeLoaded = knowledgeReady.isCompleted || withTimeoutOrNull(1_500) { knowledgeReady.await(); true } == true
        if (knowledgeLoaded) {
            if (knowledge.isEmpty()) {
                knowledge = withContext(Dispatchers.IO) { repo.allKnowledge() }
                rebuildKnowledgeIndex()
            }
            bestMatch(input)?.let { return it.answer }
        }

        // Qwen is a fallback only: local quick answers and the built-in Q&A database take priority.
        if (ai.apiKeyConfigured) {
            val history = repo.messagesForConversation(conversationId).takeLast(12).map(::toChatMessage)
            val key = repo.apiKey() ?: throw IllegalStateException("تعذر قراءة مفتاح Qwen المحفوظ. أعد إدخاله من الإعدادات.")
            return aiClient.complete(ai, key, history, input)
        }

        if (!knowledgeLoaded) return "قاعدة المعرفة المحلية ما زالت تُجهّز لأول تشغيل. جرّب سؤالك بعد لحظات، أو فعّل Qwen من الإعدادات للحصول على ردود للأسئلة غير الموجودة في الذاكرة."
        return "لم أجد إجابة مؤكدة في قاعدة المعرفة. يمكنك تفعيل Qwen من الإعدادات ليجيب عن الأسئلة التي لا تغطيها الذاكرة المحلية."
    }

    fun regenerateLastReply() {
        if (generationInProgress || _state.value.busy || _state.value.typing || _state.value.streamingReply != null) return
        generationInProgress = true
        val conversationId = selectedId.value
        activeGenerationConversationId = conversationId
        _state.update { it.copy(typing = true, busy = true, streamingReply = null) }
        generationJob = viewModelScope.launch {
            try {
                val items = repo.messagesForConversation(conversationId)
                val lastUser = items.lastOrNull { it.sender == "user" }
                if (lastUser == null) {
                    notify("لا توجد رسالة مستخدم لإعادة الرد عليها")
                    return@launch
                }
                val lastBot = items.lastOrNull { it.sender != "user" && it.id > lastUser.id }
                if (lastBot != null) repo.deleteMessagesFrom(conversationId, lastBot.id)
                val started = System.currentTimeMillis()
                val reply = try {
                    withTimeoutOrNull(28_000) { buildReply(conversationId, lastUser.text, lastUser.attachmentUri?.let(Uri::parse)) } ?: "تأخر رد مزود الذكاء الاصطناعي. تحقق من الاتصال ومفتاح Qwen ثم أعد المحاولة."
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    "تعذر إعادة إنشاء الرد: ${error.message ?: "خطأ غير معروف"}"
                }
                val remaining = 3_000L - (System.currentTimeMillis() - started)
                if (remaining > 0) delay(remaining)
                _state.update { it.copy(typing = false, streamingReply = "", busy = false) }
                revealReply(reply)
                repo.addMessage(conversationId, "bot", reply)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                notify("تعذرت إعادة إنشاء الرد: ${error.message ?: "خطأ غير معروف"}")
            } finally {
                generationInProgress = false
                activeGenerationConversationId = null
                _state.update { it.copy(typing = false, busy = false, streamingReply = null) }
            }
        }
    }

    private suspend fun rebuildKnowledgeIndex() {
        val items = knowledge
        val indexes = withContext(Dispatchers.Default) {
            val exact = items.associateBy { repo.normalize(it.question) }
            val tokensById = items.associate { item -> item.id to repo.normalize(item.question).split(' ').filter { it.length > 1 }.toSet() }
            val mutable = HashMap<String, MutableList<KnowledgeEntity>>()
            items.forEach { item -> tokensById[item.id].orEmpty().forEach { token -> mutable.getOrPut(token) { mutableListOf() }.add(item) } }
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
            val next = if (message.feedback == 1) 0 else 1
            repo.feedback(message.id, next)
            repo.updateStats(likeDelta = if (next == 1) 1 else -1)
            notify(if (next == 1) "تم تسجيل إعجابك" else "تم إلغاء الإعجاب")
        }
    }
    fun dislike(message: ChatMessage) {
        viewModelScope.launch {
            val next = if (message.feedback == -1) 0 else -1
            repo.feedback(message.id, next)
            repo.updateStats(dislikeDelta = if (next == -1) 1 else -1)
            pendingCorrection = if (next == -1) state.value.messages.lastOrNull { it.sender == "user" }?.text else null
            notify(if (next == -1) "يمكنك إرسال الإجابة الصحيحة لتحديث الذاكرة" else "تم إلغاء التقييم السلبي")
        }
    }
    fun pin(message: ChatMessage) { viewModelScope.launch { repo.pinMessage(message.id, !message.pinned); notify(if (message.pinned) "تم إلغاء التثبيت" else "تم تثبيت الرسالة") } }
    fun deleteMessage(message: ChatMessage) { viewModelScope.launch { repo.deleteMessage(message.id); notify("تم حذف الرسالة") } }
    fun editAndRemoveFollowing(message: ChatMessage) { viewModelScope.launch { repo.deleteMessagesFrom(message.conversationId, message.id); notify("تم تحميل الرسالة للتعديل") } }
    fun clearChat() {
        viewModelScope.launch {
            aiClient.cancelCurrentRequest()
            generationJob?.cancelAndJoin()
            generationInProgress = false
            activeGenerationConversationId = null
            repo.clearMessages(selectedId.value)
            _state.update { it.copy(typing = false, busy = false, streamingReply = null) }
            notify("تم مسح المحادثة الحالية")
        }
    }

    fun readDocumentForChat(uri: Uri, name: String, onReady: (String) -> Unit) {
        viewModelScope.launch {
            runCatching { repo.readDocumentText(uri, name) }
                .onSuccess { text ->
                    if (text.isBlank()) notify("لم يتم العثور على نص داخل الملف")
                    else onReady("\n\n[محتوى الملف: $name]\n${text.take(18000)}\n[نهاية الملف]")
                }
                .onFailure { notify("تعذرت قراءة الملف: ${it.message}") }
        }
    }

    fun importUri(uri: Uri, name: String) {
        viewModelScope.launch {
            runCatching { repo.importUri(uri, name) }.onSuccess { count ->
                knowledge = repo.allKnowledge(); rebuildKnowledgeIndex()
                notify(if (count > 0) "تمت إضافة $count زوج سؤال/جواب" else "لم يتم العثور على صيغة سؤال/جواب معروفة")
            }.onFailure { notify("تعذرت قراءة الملف: ${it.message ?: "خطأ غير معروف"}") }
        }
    }
    fun clearKnowledge() { viewModelScope.launch { repo.clearKnowledge(); knowledge = emptyList(); rebuildKnowledgeIndex(); notify("تم مسح الذاكرة المحلية") } }

    fun updateSettings(transform: (UserSettings) -> UserSettings) { viewModelScope.launch { repo.updateSettings(transform) } }
    fun chooseTheme(theme: String) = updateSettings { it.copy(theme = theme) }
    fun setFont(font: String) = updateSettings { it.copy(font = font) }
    fun setFontSize(size: Int) = updateSettings { it.copy(fontSize = size.coerceIn(12, 24)) }
    fun setLineHeight(value: Float) = updateSettings { it.copy(lineHeight = value.coerceIn(1.2f, 2f)) }
    fun setBubble(radius: Int) = updateSettings { it.copy(bubbleRadius = radius.coerceIn(8, 32)) }
    fun setMessageStyle(style: String) = updateSettings { it.copy(messageStyle = style, userMessageStyle = style, assistantMessageStyle = style) }
    fun setUserMessageStyle(style: String) = updateSettings { it.copy(userMessageStyle = style) }
    fun setAssistantMessageStyle(style: String) = updateSettings { it.copy(assistantMessageStyle = style) }
    fun setUserBubbleTint(tint: String) = updateSettings { it.copy(userBubbleTint = tint) }
    fun setAssistantBubbleTint(tint: String) = updateSettings { it.copy(assistantBubbleTint = tint) }
    fun setWeather(weather: String) = updateSettings { it.copy(weather = weather) }
    fun setAccent(accent: String) = updateSettings { it.copy(accent = accent) }
    fun setDensity(value: String) = updateSettings { it.copy(density = value) }
    fun setStreamSpeed(value: Float) = updateSettings { it.copy(streamSpeed = value) }
    fun setVoiceSpeed(value: Float) = updateSettings { it.copy(voiceSpeed = value) }
    fun setReduceMotion(value: Boolean) = updateSettings { it.copy(reduceMotion = value) }
    fun setWallpaper(value: String) = updateSettings { it.copy(wallpaper = value) }
    fun reverseMessages() = updateSettings { it.copy(reverseMessages = !it.reverseMessages) }

    fun saveAiSettings(baseUrl: String, model: String, apiKey: String) {
        viewModelScope.launch {
            runCatching { repo.updateAiSettings(baseUrl, model, apiKey.takeIf { it.isNotBlank() }) }
                .onSuccess { notify("تم حفظ إعدادات مزود الذكاء الاصطناعي") }
                .onFailure { notify(it.message ?: "تعذر حفظ الإعدادات") }
        }
    }
    fun testAiSettings(baseUrl: String, model: String, enteredKey: String) {
        viewModelScope.launch {
            val key = enteredKey.ifBlank { runCatching { repo.apiKey().orEmpty() }.getOrDefault("") }
            if (key.isBlank()) { notify("أدخل مفتاح API أولاً أو احفظ مفتاحاً سابقاً"); return@launch }
            _state.update { it.copy(busy = true) }
            try {
                aiClient.complete(AiSettings(baseUrl = baseUrl.trim(), model = model.trim(), apiKeyConfigured = true), key, emptyList(), "أجب بكلمة واحدة فقط: متصل")
                notify("نجح الاتصال بالمزود واستقبل التطبيق رداً")
            } catch (error: Exception) {
                notify("فشل اختبار الاتصال: ${error.message ?: "خطأ غير معروف"}")
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }

    fun clearAiKey() { viewModelScope.launch { repo.clearApiKey(); notify("تم حذف مفتاح API المحفوظ") } }

    fun translate(text: String) {
        viewModelScope.launch {
            _state.update { it.copy(busy = true) }
            val translated = runCatching { kotlinx.coroutines.withTimeout(15_000) { com.sidra.fox.data.TranslationClient.service.translate(text).responseData?.translatedText } }
                .getOrNull() ?: "تعذر الاتصال بخدمة الترجمة."
            repo.addMessage(selectedId.value, "bot", "🌐 EN: $translated")
            _state.update { it.copy(busy = false) }
        }
    }

    fun startGame(type: String) {
        viewModelScope.launch {
            knowledgeReady.await()
            if (knowledge.isEmpty()) { knowledge = repo.allKnowledge(); rebuildKnowledgeIndex() }
            val item = knowledge.randomOrNull()
            if (item == null) repo.addMessage(selectedId.value, "bot", "أضف أسئلة إلى الذاكرة أولاً.")
            else {
                pendingCorrection = "GAME:${item.answer}"
                val prompt = if (type == "challenge") "⚡ تحدي الأسئلة!\n${item.question}" else "🎮 لعبة الأسئلة!\n\n${item.question}\n\nاكتب إجابتك."
                repo.addMessage(selectedId.value, "bot", prompt)
            }
        }
    }

    suspend fun exportBackup(): String = repo.exportBackup()
    fun importBackup(json: String) {
        viewModelScope.launch {
            runCatching { repo.importBackup(json); knowledge = repo.allKnowledge(); rebuildKnowledgeIndex() }
                .onSuccess { notify("تم استيراد النسخة الاحتياطية") }
                .onFailure { notify("ملف النسخة الاحتياطية غير صالح: ${it.message ?: ""}") }
        }
    }
}
