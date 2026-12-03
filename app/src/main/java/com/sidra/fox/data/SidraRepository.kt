package com.sidra.fox.data

import android.content.Context
import android.net.Uri
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader

private val Context.sidraStore by preferencesDataStore(name = "sidra_preferences")

class SidraRepository(
    private val context: Context,
    private val dao: SidraDao
) {
    val messages: Flow<List<MessageEntity>> = dao.observeMessages()
    val knowledgeCount: Flow<Int> = dao.observeKnowledgeCount()

    private object Keys {
        val theme = stringPreferencesKey("theme")
        val font = stringPreferencesKey("font")
        val fontSize = intPreferencesKey("font_size")
        val bubbleRadius = intPreferencesKey("bubble_radius")
        val messageStyle = stringPreferencesKey("message_style")
        val seedVersion = intPreferencesKey("seed_version")
        val weather = stringPreferencesKey("weather")
        val accent = stringPreferencesKey("accent")
        val lineHeight = floatPreferencesKey("line_height")
        val reverse = booleanPreferencesKey("reverse_messages")
        val xp = intPreferencesKey("xp")
        val coins = intPreferencesKey("coins")
        val questions = intPreferencesKey("questions")
        val likes = intPreferencesKey("likes")
        val dislikes = intPreferencesKey("dislikes")
    }

    val settings: Flow<UserSettings> = context.sidraStore.data.map { p ->
        UserSettings(
            theme = p[Keys.theme] ?: "night",
            font = p[Keys.font] ?: "cairo",
            fontSize = p[Keys.fontSize] ?: 15,
            bubbleRadius = p[Keys.bubbleRadius] ?: 20,
            messageStyle = p[Keys.messageStyle] ?: "classic",
            weather = p[Keys.weather] ?: "none",
            accent = p[Keys.accent] ?: "default",
            lineHeight = p[Keys.lineHeight] ?: 1.55f,
            reverseMessages = p[Keys.reverse] ?: false
        )
    }

    val stats: Flow<SidraStats> = context.sidraStore.data.map { p ->
        SidraStats(
            xp = p[Keys.xp] ?: 0,
            coins = p[Keys.coins] ?: 0,
            level = ((p[Keys.xp] ?: 0) / 100) + 1,
            questions = p[Keys.questions] ?: 0,
            likes = p[Keys.likes] ?: 0,
            dislikes = p[Keys.dislikes] ?: 0
        )
    }

    suspend fun updateSettings(transform: (UserSettings) -> UserSettings) {
        val current = settingsSnapshot()
        val next = transform(current)
        context.sidraStore.edit { p ->
            p[Keys.theme] = next.theme
            p[Keys.font] = next.font
            p[Keys.fontSize] = next.fontSize
            p[Keys.bubbleRadius] = next.bubbleRadius
            p[Keys.messageStyle] = next.messageStyle
            p[Keys.weather] = next.weather
            p[Keys.accent] = next.accent
            p[Keys.lineHeight] = next.lineHeight
            p[Keys.reverse] = next.reverseMessages
        }
    }

    private suspend fun settingsSnapshot(): UserSettings = settings.first()

    suspend fun addMessage(sender: String, text: String, timestamp: Long = System.currentTimeMillis()) {
        dao.insertMessage(MessageEntity(sender = sender, text = text, timestamp = timestamp))
    }

    suspend fun pinMessage(id: Long, pinned: Boolean) = dao.setPinned(id, pinned)
    suspend fun feedback(id: Long, value: Int) = dao.setFeedback(id, value)
    suspend fun clearMessages() = dao.clearMessages()
    suspend fun deleteMessages(ids: List<Long>) = dao.deleteMessages(ids)

    suspend fun updateStats(
        xpDelta: Int = 0,
        coinDelta: Int = 0,
        questionDelta: Int = 0,
        likeDelta: Int = 0,
        dislikeDelta: Int = 0
    ) {
        context.sidraStore.edit { p ->
            p[Keys.xp] = ((p[Keys.xp] ?: 0) + xpDelta).coerceAtLeast(0)
            p[Keys.coins] = ((p[Keys.coins] ?: 0) + coinDelta).coerceAtLeast(0)
            p[Keys.questions] = ((p[Keys.questions] ?: 0) + questionDelta).coerceAtLeast(0)
            p[Keys.likes] = ((p[Keys.likes] ?: 0) + likeDelta).coerceAtLeast(0)
            p[Keys.dislikes] = ((p[Keys.dislikes] ?: 0) + dislikeDelta).coerceAtLeast(0)
        }
    }

    suspend fun allKnowledge(): List<KnowledgeEntity> = dao.allKnowledge()

    suspend fun importText(content: String, source: String): Int = withContext(Dispatchers.IO) {
        val pairs = parsePairs(content, source)
        if (pairs.isNotEmpty()) dao.insertKnowledge(pairs)
        pairs.size
    }

    suspend fun importUri(uri: Uri, displayName: String): Int = withContext(Dispatchers.IO) {
        val content = context.contentResolver.openInputStream(uri)?.use { input ->
            if (displayName.endsWith(".pdf", true)) {
                PDDocument.load(input).use { pdf ->
                    PDFTextStripper().getText(pdf)
                }
            } else {
                BufferedReader(InputStreamReader(input, Charsets.UTF_8)).use { it.readText() }
            }
        }.orEmpty()
        importText(content, displayName)
    }

    suspend fun clearKnowledge() = dao.clearKnowledge()

    private fun parsePairs(content: String, source: String): List<KnowledgeEntity> {
        val pattern = Regex(
            "(?:^|\\n)\\s*(?:سؤال|question)\\s*[:：]\\s*(.*?)\\s*\\n\\s*(?:جواب|إجابة|answer)\\s*[:：]\\s*(.*?)(?=\\n\\s*(?:سؤال|question)\\s*[:：]|\\z)",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        return pattern.findAll(content).mapNotNull { match ->
            val q = match.groupValues[1].trim()
            val a = match.groupValues[2].trim()
            if (q.length < 2 || a.length < 2) null else KnowledgeEntity(question = q, answer = a, source = source, questionKey = normalize(q))
        }.distinctBy { normalize(it.question) }.toList()
    }

    suspend fun seedBuiltInKnowledge(): Int = withContext(Dispatchers.IO) {
        val seeded = context.sidraStore.data.first()[Keys.seedVersion] ?: 0
        if (seeded >= 1) return@withContext 0
        val combined = buildString {
            context.assets.open("data.txt").bufferedReader(Charsets.UTF_8).use { append(it.readText()) }
            append("\n\n")
            context.assets.open("sidra_extra_qa.txt").bufferedReader(Charsets.UTF_8).use { append(it.readText()) }
        }
        val pairs = parsePairs(combined, "Sidra Fox · قاعدة مدمجة")
        pairs.chunked(400).forEach { dao.insertKnowledge(it) }
        context.sidraStore.edit { it[Keys.seedVersion] = 1 }
        pairs.size
    }

    fun normalize(value: String): String = value
        .lowercase()
        .replace(Regex("[\\u064B-\\u0652\\u0670\\u0640]"), "")
        .replace(Regex("[أإآٱ]"), "ا")
        .replace("ة", "ه")
        .replace("ى", "ي")
        .replace(Regex("[!؟?.,،؛;:\"'()\\[\\]{}«»]+"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()
}
