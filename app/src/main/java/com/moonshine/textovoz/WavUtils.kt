package com.moonshine.textovoz

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

object WavUtils {

    fun merge(parts: List<File>, output: File) {
        require(parts.isNotEmpty()) { "No hay fragmentos WAV para unir" }
        output.parentFile?.mkdirs()

        var totalPcmBytes = 0L
        var headerCopied = false

        FileOutputStream(output).use { out ->
            for (part in parts) {
                require(part.exists() && part.length() > 44) {
                    "Fragmento WAV inválido: ${part.name}"
                }
                FileInputStream(part).use { input ->
                    val header = ByteArray(44)
                    val readHeader = input.read(header)
                    require(readHeader == 44) { "Encabezado WAV incompleto" }

                    if (!headerCopied) {
                        out.write(header)
                        headerCopied = true
                    }

                    val buf = ByteArray(8192)
                    var n: Int
                    while (input.read(buf).also { n = it } != -1) {
                        out.write(buf, 0, n)
                        totalPcmBytes += n
                    }
                }
            }
        }

        val riffChunkSize = (36L + totalPcmBytes).coerceAtMost(0xFFFFFFFFL).toInt()
        val dataChunkSize = totalPcmBytes.coerceAtMost(0xFFFFFFFFL).toInt()

        RandomAccessFile(output, "rw").use { raf ->
            raf.seek(4)
            raf.write(intToLittleEndian(riffChunkSize))
            raf.seek(40)
            raf.write(intToLittleEndian(dataChunkSize))
        }
    }

    private fun intToLittleEndian(value: Int): ByteArray {
        return ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()
    }
}
