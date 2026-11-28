package com.moonshine.textovoz

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.text.Html
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.Charset
import java.util.zip.ZipInputStream

object BookLoader {

    private const val MAX_CHARS = 1_500_000

    fun load(context: Context, uri: Uri): Pair<String, String> {
        val nombre = obtenerNombre(context, uri) ?: "libro.txt"
        val lower = nombre.lowercase()

        val rawText = if (lower.endsWith(".epub")) {
            leerEpub(context, uri)
        } else {
            leerTextoPlano(context, uri, lower.endsWith(".html") || lower.endsWith(".htm"))
        }

        val limpio = rawText.replace("\r\n", "\n").replace("\r", "\n").trim()
        require(limpio.isNotEmpty()) { "El archivo está vacío o no contiene texto legible" }

        val finalText = if (limpio.length > MAX_CHARS) {
            limpio.substring(0, MAX_CHARS) + "\n\n[Texto truncado a $MAX_CHARS caracteres para proteger la memoria]"
        } else {
            limpio
        }
        return finalText to nombre
    }

    private fun obtenerNombre(context: Context, uri: Uri): String? {
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) {
                return cursor.getString(idx)
            }
        }
        return uri.lastPathSegment
    }

    private fun leerTextoPlano(context: Context, uri: Uri, esHtml: Boolean): String {
        val stream = context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("No se pudo abrir el archivo")
        stream.use { input ->
            val sb = StringBuilder()
            BufferedReader(InputStreamReader(input, Charset.forName("UTF-8"))).use { reader ->
                val buffer = CharArray(4096)
                var leidos: Int
                while (reader.read(buffer).also { leidos = it } != -1) {
                    if (sb.length + leidos > MAX_CHARS) {
                        sb.append(buffer, 0, (MAX_CHARS - sb.length).coerceAtLeast(0))
                        break
                    }
                    sb.append(buffer, 0, leidos)
                }
            }
            val texto = sb.toString()
            return if (esHtml) {
                @Suppress("DEPRECATION")
                Html.fromHtml(texto).toString()
            } else {
                texto
            }
        }
    }

    private fun leerEpub(context: Context, uri: Uri): String {
        val stream = context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("No se pudo abrir el EPUB")
        val sb = StringBuilder()
        ZipInputStream(stream.buffered()).use { zip ->
            var entry = zip.nextEntry
            while (entry != null && sb.length < MAX_CHARS) {
                val name = entry.name.lowercase()
                if (!entry.isDirectory && (name.endsWith(".xhtml") || name.endsWith(".html") || name.endsWith(".htm"))) {
                    val htmlBytes = zip.readBytes()
                    val htmlStr = String(htmlBytes, Charsets.UTF_8)
                    @Suppress("DEPRECATION")
                    val plain = Html.fromHtml(htmlStr).toString().trim()
                    if (plain.isNotEmpty()) {
                        sb.append(plain).append("\n\n")
                    }
                }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }
        return sb.toString()
    }
}
