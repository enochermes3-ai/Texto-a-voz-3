package com.moonshine.textovoz

import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import java.io.File

class AudiobookMaker(
    private val tts: TextToSpeech,
    private val voice: Voice?,
    private val pitch: Float,
    private val speechRate: Float,
    private val onProgress: (hecho: Int, total: Int) -> Unit,
    private val onFinished: (File) -> Unit,
    private val onError: (String) -> Unit
) {
    private val chunks = mutableListOf<String>()
    private lateinit var tempDir: File
    private lateinit var outFile: File
    private var index = 0
    private var failed = false

    fun start(text: String, output: File) {
        chunks.clear()
        chunks.addAll(chunkText(text, 3500))
        if (chunks.isEmpty()) {
            onError("No hay texto que convertir")
            return
        }
        outFile = output
        tempDir = File(output.parentFile, ".tmp_" + System.currentTimeMillis())
        tempDir.mkdirs()
        index = 0
        failed = false

        tts.stop()
        aplicarConfiguracionVoz()
        onProgress(0, chunks.size)
        synthesizeNext()
    }

    private fun aplicarConfiguracionVoz() {
        try {
            if (voice != null) {
                tts.voice = voice
            }
        } catch (_: Exception) {}
        tts.setPitch(pitch.coerceIn(0.5f, 2.0f))
        tts.setSpeechRate(speechRate.coerceIn(0.5f, 2.0f))
    }

    private fun synthesizeNext() {
        if (failed) return
        if (index >= chunks.size) {
            mergeAndFinish()
            return
        }

        aplicarConfiguracionVoz()
        val file = File(tempDir, "chunk_%04d.wav".format(index))
        val id = "ab_chunk_$index"

        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) {
                if (!failed) {
                    failed = true
                    onError("Error al sintetizar el fragmento ${index + 1}. Revisa los datos de voz del sistema.")
                }
            }
            override fun onDone(id: String?) {
                if (failed) return
                if (file.exists() && file.length() > 44) {
                    index++
                    onProgress(index, chunks.size)
                    synthesizeNext()
                } else {
                    failed = true
                    onError("El motor TTS no generó audio. Revisa 'Servicios de voz de Google' en Ajustes.")
                }
            }
        })

        val result = tts.synthesizeToFile(chunks[index], null, file, id)
        if (result != TextToSpeech.SUCCESS) {
            failed = true
            onError("No se pudo iniciar la síntesis de voz")
        }
    }

    private fun mergeAndFinish() {
        try {
            val parts = (0 until chunks.size).map {
                File(tempDir, "chunk_%04d.wav".format(it))
            }
            WavUtils.merge(parts, outFile)
            tempDir.deleteRecursively()
            onFinished(outFile)
        } catch (e: Exception) {
            failed = true
            tempDir.deleteRecursively()
            onError("Error al unir el audio: " + (e.message ?: "desconocido"))
        }
    }

    private fun chunkText(text: String, max: Int): List<String> {
        val sentences = splitSentences(text)
        val result = mutableListOf<String>()
        val sb = StringBuilder()
        for (s in sentences) {
            if (sb.length + s.length > max && sb.isNotEmpty()) {
                result.add(sb.toString())
                sb.clear()
            }
            sb.append(s)
        }
        if (sb.isNotEmpty()) result.add(sb.toString())
        return result
    }

    private fun splitSentences(text: String): List<String> {
        val re = Regex("[^.!?\n]+[.!?\n]*\\s*")
        val list = re.findAll(text).map { it.value }.toMutableList()
        if (list.isEmpty() && text.isNotBlank()) list.add(text)
        return list
    }
}
