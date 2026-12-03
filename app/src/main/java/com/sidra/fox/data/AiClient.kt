package com.sidra.fox.data

import android.content.Context
import android.net.Uri
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** OpenAI Chat Completions compatible transport. The provider is optional and configured by the user. */
class AiClient(private val context: Context) {
    @Volatile private var activeConnection: HttpURLConnection? = null

    fun cancelCurrentRequest() {
        activeConnection?.disconnect()
    }

    suspend fun complete(
        config: AiSettings,
        apiKey: String,
        history: List<ChatMessage>,
        prompt: String,
        imageUri: Uri? = null
    ): String = withContext(Dispatchers.IO) {
        require(apiKey.isNotBlank()) { "أدخل مفتاح API أولاً." }
        val endpoint = config.baseUrl.trim().trimEnd('/')
        require(endpoint.startsWith("https://", ignoreCase = true)) { "عنوان API يجب أن يبدأ بـ HTTPS." }
        require(config.model.isNotBlank()) { "اسم النموذج مطلوب." }
        val url = if (endpoint.endsWith("/chat/completions")) endpoint else "$endpoint/chat/completions"
        val messages = JSONArray()
        messages.put(JSONObject().put("role", "system").put("content", "أنت مساعد Sidra Fox. أجب بلغة المستخدم وبشكل واضح ومنظم. لا تدّعِ أنك حللت ملفاً أو صورة لم تتمكن من قراءتها."))
        history.takeLast(12).forEach { item ->
            val role = if (item.sender == "user") "user" else "assistant"
            val content = if (item.sender == "user" && item.attachmentUri != null && item.id == history.lastOrNull()?.id && imageUri != null) {
                multimodalContent(item.text.ifBlank { "حلل الصورة المرفقة وأجب عن طلبي." }, imageUri)
            } else item.text
            messages.put(JSONObject().put("role", role).put("content", content))
        }
        if (history.isEmpty() || history.last().sender != "user") {
            val content: Any = if (imageUri != null) multimodalContent(prompt.ifBlank { "حلل هذه الصورة." }, imageUri) else prompt
            messages.put(JSONObject().put("role", "user").put("content", content))
        }
        val body = JSONObject()
            .put("model", config.model)
            .put("messages", messages)
            .put("temperature", 0.7)
        var attempt = 0
        while (true) {
            val connection = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 12_000
                readTimeout = 25_000
                instanceFollowRedirects = false
                doOutput = true
                setRequestProperty("Authorization", "Bearer $apiKey")
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
            activeConnection = connection
            try {
                connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                currentCoroutineContext().ensureActive()
                val status = connection.responseCode
                val stream = if (status in 200..299) connection.inputStream else connection.errorStream
                val response = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                currentCoroutineContext().ensureActive()
                if ((status == 429 || status in 500..599) && attempt < 2) {
                    attempt++
                    delay(500L * (1 shl attempt))
                    continue
                }
                if (status !in 200..299) {
                    val detail = runCatching { JSONObject(response).optJSONObject("error")?.optString("message") }.getOrNull()
                    throw IllegalStateException(detail?.takeIf { it.isNotBlank() } ?: "فشل مزود الذكاء الاصطناعي (HTTP $status).")
                }
                val content = JSONObject(response).optJSONArray("choices")
                    ?.optJSONObject(0)?.optJSONObject("message")?.opt("content")
                return@withContext when (content) {
                    is String -> content.trim()
                    is JSONArray -> buildString {
                        for (i in 0 until content.length()) {
                            val part = content.optJSONObject(i)?.optString("text").orEmpty()
                            if (part.isNotBlank()) append(part).append('\n')
                        }
                    }.trim()
                    else -> "لم يرجع مزود الذكاء الاصطناعي نصاً قابلاً للعرض."
                }.ifBlank { "وصل رد فارغ من مزود الذكاء الاصطناعي." }
            } catch (error: IOException) {
                currentCoroutineContext().ensureActive()
                if (attempt >= 2) throw IllegalStateException("تعذر الاتصال بمزود الذكاء الاصطناعي بعد محاولتين إضافيتين: ${error.message ?: "مشكلة شبكة"}", error)
                attempt++
                delay(500L * (1 shl attempt))
            } finally {
                if (activeConnection === connection) activeConnection = null
                connection.disconnect()
            }
        }
        @Suppress("UNREACHABLE_CODE")
        "تعذر إكمال الطلب."
    }

    private fun multimodalContent(prompt: String, uri: Uri): JSONArray {
        val mime = context.contentResolver.getType(uri)?.takeIf { it.startsWith("image/") } ?: "image/jpeg"
        val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8 * 1024)
            var total = 0
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                require(total <= 8 * 1024 * 1024) { "حجم الصورة يتجاوز 8 ميغابايت." }
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        } ?: throw IllegalStateException("تعذرت قراءة الصورة المرفقة.")
        val data = "data:$mime;base64,${Base64.encodeToString(bytes, Base64.NO_WRAP)}"
        return JSONArray()
            .put(JSONObject().put("type", "text").put("text", prompt))
            .put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", data).put("detail", "auto")))
    }
}
