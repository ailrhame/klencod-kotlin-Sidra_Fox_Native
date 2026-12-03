package com.sidra.fox.data

import android.content.Context
import dev.ffmpegkit.llama.Llama
import dev.ffmpegkit.llama.LlamaConfig
import dev.ffmpegkit.llama.LlamaModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Fully on-device Qwen inference. Network is used only for the one-time model download. */
class LocalQwenEngine(context: Context) {
    private val appContext = context.applicationContext
    private val modelDir = File(appContext.getExternalFilesDir(null) ?: appContext.filesDir, "sidra-models")
    private val modelFile = File(modelDir, MODEL_FILE)
    private val inferenceMutex = Mutex()
    private var loadedModel: LlamaModel? = null

    fun isModelReady(): Boolean = modelFile.exists() && modelFile.length() > MIN_MODEL_BYTES
    fun modelBytes(): Long = if (isModelReady()) modelFile.length() else 0L

    suspend fun download(onProgress: (Float) -> Unit) = withContext(Dispatchers.IO) {
        modelDir.mkdirs()
        val partial = File(modelDir, "$MODEL_FILE.part")
        partial.delete()
        val connection = (URL(MODEL_URL).openConnection() as HttpURLConnection).apply {
            connectTimeout = 25_000
            readTimeout = 90_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "SidraFox-Android")
        }
        try {
            connection.connect()
            val status = connection.responseCode
            check(status in 200..299) { "تعذر تنزيل النموذج (HTTP $status)." }
            val total = connection.contentLengthLong
            BufferedInputStream(connection.inputStream).use { input ->
                BufferedOutputStream(partial.outputStream()).use { output ->
                    val buffer = ByteArray(1024 * 1024)
                    var received = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        received += count
                        if (total > 0 && (received % (5L * 1024L * 1024L) < count || received == total)) {
                            onProgress((received.toFloat() / total).coerceIn(0f, 1f))
                        }
                    }
                }
            }
            check(partial.length() > MIN_MODEL_BYTES) { "ملف النموذج الذي تم تنزيله أصغر من الحجم المتوقع." }
            if (modelFile.exists()) modelFile.delete()
            check(partial.renameTo(modelFile)) { "تعذر حفظ ملف النموذج في مساحة التطبيق." }
            onProgress(1f)
        } catch (error: Exception) {
            partial.delete()
            throw error
        } finally {
            connection.disconnect()
        }
    }

    suspend fun deleteModel() = inferenceMutex.withLock {
        loadedModel?.let(Llama::releaseModel)
        loadedModel = null
        withContext(Dispatchers.IO) { modelFile.delete() }
    }

    suspend fun generate(prompt: String, history: List<ChatMessage>): String = inferenceMutex.withLock {
        check(isModelReady()) { "نموذج Qwen المحلي غير مثبت بعد. نزّله من إعدادات التطبيق أولاً." }
        withContext(Dispatchers.Default) {
            val model = loadedModel ?: Llama.loadModel(
                modelPath = modelFile.absolutePath,
                config = LlamaConfig(contextSize = 2048, threads = 4)
            ).also { loadedModel = it }
            val transcript = buildString {
                history.takeLast(6).forEach { message ->
                    append(if (message.sender == "user") "المستخدم: " else "سدرة: ")
                    append(message.text.take(700)).append('\n')
                }
                append("المستخدم: ").append(prompt.take(3000)).append("\nسدرة:")
            }
            val result = Llama.complete(
                model,
                prompt = transcript,
                systemPrompt = "أنت سدرة، مساعد عربي محلي داخل تطبيق Sidra Fox. أجب بالعربية الواضحة وباختصار مفيد. إذا لم تعرف، قل إنك لا تعرف ولا تختلق حقائق.",
                maxTokens = 256
            )
            result.text.trim().ifBlank { "لم يتمكن النموذج المحلي من إنشاء إجابة. حاول صياغة السؤال بطريقة أخرى." }
        }
    }

    companion object {
        const val MODEL_FILE = "Qwen3-0.6B-Q4_K_M.gguf"
        const val MODEL_URL = "https://huggingface.co/tensorblock/Qwen_Qwen3-0.6B-GGUF/resolve/main/Qwen3-0.6B-Q4_K_M.gguf?download=true"
        const val MIN_MODEL_BYTES = 300L * 1024L * 1024L
    }
}
