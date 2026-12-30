package com.glidevoice.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/**
 * On-device Telegram TinyASR streaming speech-to-text engine via JNI.
 * Models are stored gzipped in APK assets and inflated once into filesDir/models/.
 */
class TinyAsrEngine(private val context: Context) {

    interface Listener {
        fun onStatus(message: String)
        fun onLevel(level: Float)
        fun onPartial(text: String)
        fun onCommit(text: String)
        fun onReplace(text: String)
        fun onStopped()
        fun onError(message: String)
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "tinyasr-worker").apply {
            priority = Thread.MAX_PRIORITY - 1
            isDaemon = true
        }
    }

    @Volatile
    private var modelsHandle: Long = 0L

    @Volatile
    private var modelsLoading: Boolean = false

    private val recording = AtomicBoolean(false)
    private var audioThread: Thread? = null

    val isRecording: Boolean
        get() = recording.get()

    val isModelLoaded: Boolean
        get() = modelsHandle != 0L

    fun warmUpAsync() {
        if (modelsHandle != 0L || modelsLoading) return
        worker.execute {
            try {
                ensureModelsLoaded(null)
            } catch (_: Exception) {
                // Will report cleanly when user taps mic
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun startListening(lang: String, beam: Int, listener: Listener) {
        if (recording.get()) return
        recording.set(true)
        mainHandler.post { listener.onStatus("Preparing…") }

        worker.execute {
            var sessionHandle = 0L
            var record: AudioRecord? = null
            try {
                if (!recording.get()) return@execute
                ensureModelsLoaded(listener)
                if (!recording.get()) return@execute

                nativePinBigCores()
                sessionHandle = nativeSessionNew(modelsHandle, lang, beam, /* lowCpu = */ false)
                if (sessionHandle == 0L) {
                    throw RuntimeException("Could not start ASR session")
                }

                val sampleRate = 16000
                val channel = AudioFormat.CHANNEL_IN_MONO
                val encoding = AudioFormat.ENCODING_PCM_16BIT
                val minBuf = AudioRecord.getMinBufferSize(sampleRate, channel, encoding)
                val bufSamples = maxOf(minBuf / 2, 1600) // ~100ms chunks

                record = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    sampleRate,
                    channel,
                    encoding,
                    bufSamples * 4
                )
                if (record.state != AudioRecord.STATE_INITIALIZED) {
                    throw RuntimeException("Microphone unavailable")
                }

                val pcm16 = ShortArray(bufSamples)
                val pcmF32 = FloatArray(bufSamples)
                record.startRecording()
                mainHandler.post { listener.onStatus("Listening…") }

                while (recording.get()) {
                    val read = record.read(pcm16, 0, pcm16.size)
                    if (read <= 0) continue

                    var sumSq = 0.0
                    for (i in 0 until read) {
                        val v = pcm16[i] / 32768.0f
                        pcmF32[i] = v
                        sumSq += v * v
                    }
                    val rms = sqrt(sumSq / read).toFloat()
                    val level = (rms * 6.5f).coerceIn(0f, 1f)
                    mainHandler.post { listener.onLevel(level) }

                    val json = nativeSessionPush(sessionHandle, pcmF32, read)
                    dispatchEvents(json, listener)
                }

                try {
                    record.stop()
                } catch (_: Exception) {
                }

                mainHandler.post {
                    listener.onLevel(0f)
                    listener.onStatus("Finalizing…")
                }
                val finalJson = nativeSessionFinish(sessionHandle)
                dispatchEvents(finalJson, listener)
            } catch (t: Throwable) {
                recording.set(false)
                val msg = t.message?.take(80) ?: "Voice error"
                mainHandler.post { listener.onError(msg) }
            } finally {
                recording.set(false)
                try {
                    record?.release()
                } catch (_: Exception) {
                }
                if (sessionHandle != 0L) {
                    nativeSessionFree(sessionHandle)
                }
                mainHandler.post { listener.onStopped() }
            }
        }
    }

    fun stopListening() {
        recording.set(false)
    }

    fun unload() {
        if (recording.get()) {
            recording.set(false)
        }
        worker.execute {
            val h = modelsHandle
            modelsHandle = 0L
            if (h != 0L) {
                nativeFreeModels(h)
            }
        }
    }

    private fun ensureModelsLoaded(listener: Listener?) {
        if (modelsHandle != 0L) return
        modelsLoading = true
        try {
            val dir = File(context.filesDir, "models")
            if (!dir.exists()) dir.mkdirs()

            val asrFile = File(dir, "en-es-it-pt.tzf")
            val vadFile = File(dir, "silero_vad.onnx")

            if (!asrFile.exists() || asrFile.length() < 10_000_000L) {
                listener?.let { mainHandler.post { it.onStatus("Unpacking voice model…") } }
                copyAsset("en-es-it-pt.tzf", asrFile)
            }
            if (!vadFile.exists() || vadFile.length() < 500_000L) {
                copyAsset("silero_vad.onnx", vadFile)
            }

            listener?.let { mainHandler.post { it.onStatus("Loading TinyASR…") } }
            val h = nativeLoadFile(asrFile.absolutePath, vadFile.absolutePath, 0)
            if (h == 0L) {
                throw RuntimeException("Failed to load TinyASR model")
            }
            modelsHandle = h
        } finally {
            modelsLoading = false
        }
    }

    private fun copyAsset(assetName: String, target: File) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        context.assets.open(assetName).use { input ->
            FileOutputStream(tmp).use { out ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                }
                out.fd.sync()
            }
        }
        if (target.exists()) target.delete()
        tmp.renameTo(target)
    }

    private fun dispatchEvents(json: String, listener: Listener) {
        if (json.isEmpty() || json == "[]") return
        val arr = try {
            JSONArray(json)
        } catch (_: Exception) {
            return
        }
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            when (obj.optString("type")) {
                "commit" -> {
                    val text = joinWords(obj.optJSONArray("words"))
                    if (text.isNotEmpty()) {
                        mainHandler.post { listener.onCommit(text) }
                    }
                }
                "replace" -> {
                    val text = joinWords(obj.optJSONArray("words"))
                    if (text.isNotEmpty()) {
                        mainHandler.post { listener.onReplace(text) }
                    }
                }
                "partial" -> {
                    val open = joinWords(obj.optJSONArray("open"))
                    val tail = joinWords(obj.optJSONArray("tail"))
                    val combined = when {
                        open.isEmpty() -> tail
                        tail.isEmpty() -> open
                        else -> "$open $tail"
                    }
                    mainHandler.post { listener.onPartial(combined) }
                }
            }
        }
    }

    private fun joinWords(arr: JSONArray?): String {
        if (arr == null || arr.length() == 0) return ""
        val sb = StringBuilder()
        for (i in 0 until arr.length()) {
            val w = arr.optJSONObject(i) ?: continue
            val t = w.optString("text")
            if (t.isEmpty()) continue
            val join = w.optBoolean("join", false)
            if (sb.isNotEmpty() && !join && !sb.endsWith("\n") && !sb.endsWith(" ")) {
                sb.append(' ')
            }
            sb.append(t)
        }
        return sb.toString().trim()
    }

    fun shutdown() {
        recording.set(false)
        audioThread = null
        worker.execute {
            val h = modelsHandle
            modelsHandle = 0L
            if (h != 0L) nativeFreeModels(h)
        }
        worker.shutdown()
    }

    companion object {
        init {
            System.loadLibrary("tinyasr_jni")
        }

        @JvmStatic
        external fun nativeVersion(): Int

        @JvmStatic
        external fun nativeLoadFile(asrPath: String, vadPath: String, threads: Int): Long

        @JvmStatic
        external fun nativeFreeModels(handle: Long)

        @JvmStatic
        external fun nativePinBigCores(): Int

        @JvmStatic
        external fun nativeSessionNew(
            modelsHandle: Long,
            lang: String,
            beam: Int,
            lowCpu: Boolean
        ): Long

        @JvmStatic
        external fun nativeSessionPush(sessionHandle: Long, pcm: FloatArray, len: Int): String

        @JvmStatic
        external fun nativeSessionFinish(sessionHandle: Long): String

        @JvmStatic
        external fun nativeSessionFree(sessionHandle: Long)
    }
}
