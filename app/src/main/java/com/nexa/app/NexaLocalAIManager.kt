package com.nexa.app

import android.content.Context
import android.os.StatFs
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import org.json.JSONArray
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors

/**
 * Local NEXA IA runtime. The model is downloaded on demand and is never bundled in the APK.
 * Inference runs on CPU with a limited thread count to avoid keeping the phone's GPU busy.
 */
class NexaLocalAIManager(
    context: Context,
    private val listener: Listener
) {
    interface Listener {
        fun onStatus(status: String)
        fun onDownloadProgress(percent: Int, downloadedBytes: Long, totalBytes: Long)
        fun onReady()
        fun onChunk(fullText: String)
        fun onComplete(fullText: String)
        fun onError(message: String)
    }

    private val appContext = context.applicationContext
    private val worker = Executors.newSingleThreadExecutor()
    private val modelDirectory = File(appContext.filesDir, "nexa_ai")
    private val modelFile = File(modelDirectory, MODEL_FILE_NAME)
    private val cacheDirectory = File(appContext.cacheDir, "nexa_litert_cache")

    @Volatile private var engine: Engine? = null
    @Volatile private var activeConversation: Conversation? = null
    @Volatile private var generating = false
    @Volatile private var downloading = false
    @Volatile private var releaseRequested = false

    fun hasModel(): Boolean =
        modelFile.isFile && modelFile.length() >= MIN_VALID_MODEL_BYTES

    fun prepare() {
        releaseRequested = false
        worker.execute {
            if (!hasModel()) {
                listener.onStatus("Descarga el modelo gratuito de NEXA IA para comenzar.")
                return@execute
            }
            try {
                initializeEngine()
                listener.onReady()
            } catch (error: Throwable) {
                closeEngine()
                listener.onError("No se pudo iniciar la IA local: ${error.message ?: "error del motor"}.")
            }
        }
    }

    fun downloadModel() {
        if (downloading) return
        releaseRequested = false
        downloading = true
        worker.execute {
            var connection: HttpURLConnection? = null
            val temporaryFile = File(modelDirectory, "$MODEL_FILE_NAME.part")
            try {
                if (hasModel()) {
                    listener.onStatus("El modelo ya está instalado. Preparando NEXA IA…")
                    initializeEngine()
                    listener.onReady()
                    return@execute
                }

                val availableBytes = StatFs(appContext.filesDir.absolutePath).availableBytes
                if (availableBytes < REQUIRED_FREE_BYTES) {
                    throw IllegalStateException("Se necesitan al menos 1,3 GB libres para descargar el modelo de IA.")
                }
                if (!modelDirectory.exists() && !modelDirectory.mkdirs()) {
                    throw IllegalStateException("No se pudo crear el espacio privado para el modelo.")
                }
                temporaryFile.delete()
                listener.onStatus("Descargando modelo Qwen3 1.7B. Se necesitan aproximadamente 977 MB…")

                connection = (URL(MODEL_URL).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = true
                    connectTimeout = 30000
                    readTimeout = 120000
                    requestMethod = "GET"
                    setRequestProperty("User-Agent", "NEXA-Android/2.1")
                    setRequestProperty("Accept-Encoding", "identity")
                }

                val responseCode = connection.responseCode
                if (responseCode != HttpURLConnection.HTTP_OK) {
                    throw IllegalStateException("El servidor del modelo respondió con HTTP $responseCode.")
                }

                val reportedLength = connection.contentLengthLong
                val totalBytes = if (reportedLength > 0L) reportedLength else MODEL_ESTIMATED_BYTES
                var downloadedBytes = 0L
                var lastPercent = -1

                BufferedInputStream(connection.inputStream).use { input ->
                    BufferedOutputStream(FileOutputStream(temporaryFile)).use { output ->
                        val buffer = ByteArray(1024 * 1024)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                            downloadedBytes += count
                            val percent = ((downloadedBytes * 100L) / totalBytes)
                                .coerceIn(0L, 99L).toInt()
                            if (percent != lastPercent) {
                                lastPercent = percent
                                listener.onDownloadProgress(percent, downloadedBytes, totalBytes)
                            }
                        }
                        output.flush()
                    }
                }

                if (reportedLength > 0L && downloadedBytes != reportedLength) {
                    throw IllegalStateException("La descarga quedó incompleta. Inténtalo otra vez.")
                }
                if (downloadedBytes < MIN_VALID_MODEL_BYTES) {
                    throw IllegalStateException("El archivo recibido no parece ser el modelo completo.")
                }
                if (!temporaryFile.renameTo(modelFile)) {
                    throw IllegalStateException("No se pudo guardar el modelo descargado.")
                }

                listener.onDownloadProgress(100, downloadedBytes, downloadedBytes)
                if (releaseRequested) {
                    listener.onStatus("Modelo descargado. Abre NEXA IA para iniciar el asistente.")
                    return@execute
                }
                listener.onStatus("Modelo instalado. Preparando el motor local…")
                initializeEngine()
                listener.onReady()
            } catch (error: Throwable) {
                temporaryFile.delete()
                listener.onError(error.message ?: "No se pudo descargar el modelo de IA.")
            } finally {
                connection?.disconnect()
                downloading = false
            }
        }
    }

    fun chat(messagesJson: String) {
        worker.execute {
            var conversation: Conversation? = null
            try {
                val activeEngine = engine
                    ?: throw IllegalStateException("NEXA IA todavía se está preparando. Espera un momento.")
                val messages = JSONArray(messagesJson)
                val parsed = ArrayList<Pair<String, String>>()
                for (index in 0 until messages.length()) {
                    val item = messages.optJSONObject(index) ?: continue
                    val role = item.optString("role", "")
                    val text = item.optString("content", "")
                    if ((role == "user" || role == "assistant") && text.isNotBlank()) {
                        parsed.add(role to text)
                    }
                }

                val lastUserIndex = parsed.indexOfLast { it.first == "user" }
                if (lastUserIndex < 0) throw IllegalArgumentException("Escribe un mensaje para comenzar.")
                val userText = parsed[lastUserIndex].second
                val history = parsed.take(lastUserIndex).takeLast(MAX_HISTORY_MESSAGES).map { entry ->
                    if (entry.first == "assistant") Message.model(entry.second) else Message.user(entry.second)
                }

                val config = ConversationConfig(
                    systemInstruction = Contents.of(
                        "Eres NEXA IA, el asistente inteligente integrado en NEXA. " +
                        "Responde en español de forma clara, útil, precisa y natural. " +
                        "Explica paso a paso cuando sea necesario, no inventes datos y reconoce tus límites. " +
                        "Si una pregunta depende de información reciente, aclara que no tienes acceso a internet en esta conversación."
                    ),
                    initialMessages = history,
                    samplerConfig = SamplerConfig(topK = 40, topP = 0.9, temperature = 0.7),
                    maxOutputToken = MAX_OUTPUT_TOKENS,
                    thinkingConfig = ThinkingConfig(enableThinking = false, thinkingTokenBudget = 0)
                )

                val currentConversation = activeEngine.createConversation(config)
                conversation = currentConversation
                activeConversation = currentConversation
                generating = true
                val responseText = StringBuilder()

                currentConversation.sendMessageStream(userText, object : MessageCallback {
                    override fun onMessage(message: Message) {
                        val chunk = message.toString()
                        if (chunk.isNotEmpty()) {
                            responseText.append(chunk)
                            listener.onChunk(responseText.toString())
                        }
                    }

                    override fun onDone() {
                        val answer = responseText.toString().trim()
                        finishConversation(currentConversation)
                        if (answer.isEmpty()) {
                            listener.onError("El modelo no generó una respuesta. Inténtalo de nuevo.")
                        } else {
                            listener.onComplete(answer)
                        }
                    }

                    override fun onError(throwable: Throwable) {
                        finishConversation(currentConversation)
                        if (throwable !is CancellationException) {
                            listener.onError(throwable.message ?: "La IA local encontró un error.")
                        }
                    }
                })
            } catch (error: Throwable) {
                conversation?.let { finishConversation(it) }
                listener.onError(error.message ?: "No se pudo generar la respuesta.")
            }
        }
    }

    fun release() {
        releaseRequested = true
        val conversation = activeConversation
        if (conversation != null && generating) {
            try {
                conversation.cancelProcess()
            } catch (_: Throwable) {
                worker.execute { closeEngine() }
            }
        } else {
            worker.execute { closeEngine() }
        }
    }

    fun shutdown() {
        release()
        worker.shutdown()
    }

    private fun initializeEngine() {
        if (engine != null) return
        if (!hasModel()) throw IllegalStateException("El modelo todavía no está descargado.")
        if (!cacheDirectory.exists()) cacheDirectory.mkdirs()

        listener.onStatus("Cargando NEXA IA en el teléfono…")
        val newEngine = Engine(
            EngineConfig(
                modelPath = modelFile.absolutePath,
                backend = Backend.CPU(threadCount = 4),
                maxNumTokens = MODEL_CONTEXT_TOKENS,
                cacheDir = cacheDirectory.absolutePath
            )
        )
        try {
            newEngine.initialize()
            engine = newEngine
        } catch (error: Throwable) {
            try { newEngine.close() } catch (_: Throwable) {}
            throw error
        }
    }

    private fun finishConversation(conversation: Conversation) {
        if (activeConversation === conversation) activeConversation = null
        generating = false
        try { conversation.close() } catch (_: Throwable) {}
        if (releaseRequested) closeEngine()
    }

    private fun closeEngine() {
        val conversation = activeConversation
        activeConversation = null
        generating = false
        if (conversation != null) {
            try { conversation.close() } catch (_: Throwable) {}
        }
        val currentEngine = engine
        engine = null
        if (currentEngine != null) {
            try { currentEngine.close() } catch (_: Throwable) {}
        }
    }

    companion object {
        const val MODEL_FILE_NAME = "Qwen3-1.7B_dynamic_wi4b32_afp32.litertlm"
        const val MODEL_URL =
            "https://huggingface.co/litert-community/Qwen3-1.7B/resolve/main/Qwen3-1.7B_dynamic_wi4b32_afp32.litertlm?download=true"
        const val MODEL_ESTIMATED_BYTES = 977_000_000L
        const val MIN_VALID_MODEL_BYTES = 900_000_000L
        const val REQUIRED_FREE_BYTES = 1_300_000_000L
        const val MODEL_CONTEXT_TOKENS = 4096
        const val MAX_OUTPUT_TOKENS = 384
        const val MAX_HISTORY_MESSAGES = 8
    }
}
