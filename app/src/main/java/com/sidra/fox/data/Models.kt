package com.sidra.fox.data

data class ChatMessage(
    val id: Long,
    val sender: String,
    val text: String,
    val timestamp: Long,
    val pinned: Boolean = false,
    val feedback: Int = 0,
    val conversationId: String = "default",
    val editedAt: Long? = null,
    val replyToMessageId: Long? = null,
    val attachmentUri: String? = null
)

data class Conversation(
    val id: String,
    val title: String,
    val createdAt: Long,
    val updatedAt: Long,
    val archived: Boolean = false,
    val pinned: Boolean = false,
    val projectId: String? = null
)

data class SidraProject(
    val id: String,
    val title: String,
    val createdAt: Long
)

data class KnowledgePair(
    val id: Long = 0,
    val question: String,
    val answer: String,
    val source: String = "manual"
)

data class UserSettings(
    val theme: String = "night",
    val font: String = "cairo",
    val fontSize: Int = 15,
    val bubbleRadius: Int = 20,
    val messageStyle: String = "classic",
    val userMessageStyle: String = "gradient",
    val assistantMessageStyle: String = "minimal",
    val userBubbleTint: String = "default",
    val assistantBubbleTint: String = "default",
    val weather: String = "none",
    val accent: String = "default",
    val lineHeight: Float = 1.55f,
    val reverseMessages: Boolean = false,
    val density: String = "compact",
    val streamSpeed: Float = 1f,
    val reduceMotion: Boolean = false,
    val wallpaper: String = "plain",
    val voiceSpeed: Float = 1f
)

data class AiSettings(
    val baseUrl: String = "https://dashscope-intl.aliyuncs.com/compatible-mode/v1",
    val model: String = "qwen3.8-flash",
    val apiKeyConfigured: Boolean = false
)

data class SidraStats(
    val questions: Int = 0,
    val likes: Int = 0,
    val dislikes: Int = 0,
    val knowledgeCount: Int = 0,
    val filesCount: Int = 0
)

data class SidraState(
    val messages: List<ChatMessage> = emptyList(),
    val conversations: List<Conversation> = emptyList(),
    val projects: List<SidraProject> = emptyList(),
    val selectedConversationId: String = "default",
    val settings: UserSettings = UserSettings(),
    val aiSettings: AiSettings = AiSettings(),
    val stats: SidraStats = SidraStats(),
    val searchQuery: String = "",
    val busy: Boolean = false,
    val typing: Boolean = false,
    val streamingReply: String? = null,
    val toast: String? = null
)
