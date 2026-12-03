package com.sidra.fox.data

data class ChatMessage(
    val id: Long,
    val sender: String,
    val text: String,
    val timestamp: Long,
    val pinned: Boolean = false,
    val feedback: Int = 0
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
    val weather: String = "none",
    val accent: String = "default",
    val lineHeight: Float = 1.55f,
    val reverseMessages: Boolean = false
)

data class SidraStats(
    val xp: Int = 0,
    val coins: Int = 0,
    val level: Int = 1,
    val questions: Int = 0,
    val likes: Int = 0,
    val dislikes: Int = 0,
    val knowledgeCount: Int = 0,
    val filesCount: Int = 0
)

data class SidraState(
    val messages: List<ChatMessage> = emptyList(),
    val settings: UserSettings = UserSettings(),
    val stats: SidraStats = SidraStats(),
    val searchQuery: String = "",
    val busy: Boolean = false,
    val toast: String? = null
)
