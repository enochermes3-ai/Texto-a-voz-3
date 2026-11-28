package com.moonshine.textovoz

import android.content.ContentValues
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.text.Spannable
import android.text.style.BackgroundColorSpan
import android.view.MotionEvent
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.slider.Slider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var tts: TextToSpeech
    private lateinit var editLibro: EditText
    private lateinit var chkDesdeCursor: CheckBox
    private lateinit var spnVoz: Spinner
    private lateinit var spnPreset: Spinner
    private lateinit var sliderTono: Slider
    private lateinit var sliderVelocidad: Slider
    private lateinit var txtTono: TextView
    private lateinit var txtVelocidad: TextView
    private lateinit var txtEstado: TextView
    private lateinit var btnPlay: Button
    private lateinit var btnPausar: Button
    private lateinit var btnDetener: Button
    private lateinit var btnCrearAudiolibro: Button
    private lateinit var pbAudiolibro: ProgressBar

    private var ttsReady = false
    private var voices: List<Voice> = emptyList()
    private var selectedVoice: Voice? = null
    private var playing = false
    private var lastSentenceIndex = -1
    private var resumeCharOffset: Int? = null
    private var lastCursorPos: Int = 0
    private var generatingAudio = false

    private data class Sentence(val start: Int, val text: String)
    private var sentences: List<Sentence> = emptyList()

    private val prefs by lazy { getSharedPreferences("textovoz", MODE_PRIVATE) }

    private val openBook =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            uri?.let { cargarLibro(it) }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        editLibro = findViewById(R.id.editLibro)
        chkDesdeCursor = findViewById(R.id.chkDesdeCursor)
        spnVoz = findViewById(R.id.spnVoz)
        spnPreset = findViewById(R.id.spnPreset)
        sliderTono = findViewById(R.id.sliderTono)
        sliderVelocidad = findViewById(R.id.sliderVelocidad)
        txtTono = findViewById(R.id.txtTono)
        txtVelocidad = findViewById(R.id.txtVelocidad)
        txtEstado = findViewById(R.id.txtEstado)
        btnPlay = findViewById(R.id.btnPlay)
        btnPausar = findViewById(R.id.btnPausar)
        btnDetener = findViewById(R.id.btnDetener)
        btnCrearAudiolibro = findViewById(R.id.btnCrearAudiolibro)
        pbAudiolibro = findViewById(R.id.pbAudiolibro)

        editLibro.setTextColor(ContextCompat.getColor(this, R.color.text_editor))
        editLibro.setBackgroundColor(ContextCompat.getColor(this, R.color.bg_editor))
        editLibro.alpha = 1.0f

        editLibro.setOnTouchListener { v, event ->
            if (event.action == MotionEvent.ACTION_UP) {
                v.post {
                    val pos = editLibro.selectionStart
                    if (pos >= 0) {
                        lastCursorPos = pos.coerceIn(0, editLibro.text.length)
                        resumeCharOffset = null
                        txtEstado.text = "Cursor listo en carácter $lastCursorPos"
                    }
                }
            }
            false
        }

        findViewById<Button>(R.id.btnCargar).setOnClickListener {
            openBook.launch(arrayOf("text/*", "application/epub+zip", "application/octet-stream"))
        }
        findViewById<Button>(R.id.btnLimpiar).setOnClickListener {
            detenerLectura()
            lastCursorPos = 0
            editLibro.setText("")
            txtEstado.text = "Texto limpiado"
        }

        btnPlay.setOnClickListener { reproducir() }
        btnPausar.setOnClickListener { pausarLectura() }
        btnDetener.setOnClickListener { detenerLectura() }
        btnCrearAudiolibro.setOnClickListener { confirmarAudiolibro() }

        sliderTono.value = prefs.getFloat("pitch", 1.0f).coerceIn(0.5f, 2.0f)
        sliderVelocidad.value = prefs.getFloat("rate", 1.0f).coerceIn(0.5f, 2.0f)
        actualizarEtiquetas()

        sliderTono.addOnChangeListener { _, v, _ ->
            txtTono.text = "Tono (graves/agudas): %.2f".format(v)
            prefs.edit().putFloat("pitch", v).apply()
            if (ttsReady) tts.setPitch(v)
        }
        sliderVelocidad.addOnChangeListener { _, v, _ ->
            txtVelocidad.text = "Velocidad: %.2f".format(v)
            prefs.edit().putFloat("rate", v).apply()
            if (ttsReady) tts.setSpeechRate(v)
        }

        spnPreset.onItemSelectedListener = simpleSelected { pos ->
            aplicarPreset(pos)
        }

        btnPausar.isEnabled = false
        btnDetener.isEnabled = false
        pbAudiolibro.visibility = ProgressBar.GONE

        initTts()
    }

    private fun initTts() {
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                ttsReady = true
                tts.setPitch(sliderTono.value)
                tts.setSpeechRate(sliderVelocidad.value)
                cargarVoces()
            } else {
                Toast.makeText(
                    this,
                    "Motor de voz no disponible. Instala 'Servicios de voz de Google'.",
                    Toast.LENGTH_LONG
                ).show()
                try {
                    startActivity(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA))
                } catch (_: Exception) {}
            }
        }
    }

    private fun cargarVoces() {
        val set = tts.voices
        voices = (set?.toList() ?: emptyList())
            .filter { it.name.isNotBlank() }
            .sortedBy { it.name.lowercase() }

        if (voices.isEmpty()) {
            runOnUiThread { spnVoz.adapter = null }
            return
        }

        val savedVoiceName = prefs.getString("voice_name", null)
        val nombres = voices.map { v ->
            val loc = v.locale.displayLanguage
            val netFlag = if (v.isNetworkConnectionRequired) " (Red)" else " (Local)"
            "${v.name} · $loc$netFlag"
        }

        runOnUiThread {
            spnVoz.adapter = ArrayAdapter(
                this, android.R.layout.simple_spinner_dropdown_item, nombres
            )

            val idxSaved = voices.indexOfFirst { it.name == savedVoiceName }
            val idxDefault = voices.indexOfFirst { it.name == tts.defaultVoice?.name }
            val targetIdx = when {
                idxSaved >= 0 -> idxSaved
                idxDefault >= 0 -> idxDefault
                else -> 0
            }

            spnVoz.setSelection(targetIdx)
            aplicarVozPorIndice(targetIdx)

            spnVoz.onItemSelectedListener = simpleSelected { pos ->
                aplicarVozPorIndice(pos)
            }
        }
    }

    private fun aplicarVozPorIndice(pos: Int) {
        val v = voices.getOrNull(pos) ?: return
        selectedVoice = v
        prefs.edit().putString("voice_name", v.name).apply()
        if (ttsReady) {
            try {
                tts.voice = v
                tts.setPitch(sliderTono.value)
                tts.setSpeechRate(sliderVelocidad.value)
            } catch (_: Exception) {}
        }
    }

    private fun aplicarPreset(pos: Int) {
        if (pos <= 0) return
        when (pos) {
            1 -> { sliderTono.value = 1.00f; sliderVelocidad.value = 0.95f }
            2 -> { sliderTono.value = 0.65f; sliderVelocidad.value = 0.90f }
            3 -> { sliderTono.value = 1.55f; sliderVelocidad.value = 1.05f }
            4 -> { sliderTono.value = 1.00f; sliderVelocidad.value = 1.55f }
            5 -> { sliderTono.value = 1.00f; sliderVelocidad.value = 0.65f }
        }
        prefs.edit()
            .putFloat("pitch", sliderTono.value)
            .putFloat("rate", sliderVelocidad.value)
            .apply()
        actualizarEtiquetas()
        if (ttsReady) {
            tts.setPitch(sliderTono.value)
            tts.setSpeechRate(sliderVelocidad.value)
        }
    }

    private fun cargarLibro(uri: android.net.Uri) {
        detenerLectura()
        txtEstado.text = "Cargando libro..."
        Thread {
            try {
                val (texto, nombre) = BookLoader.load(this, uri)
                runOnUiThread {
                    lastCursorPos = 0
                    resumeCharOffset = null
                    editLibro.setText(texto)
                    editLibro.setTextColor(ContextCompat.getColor(this, R.color.text_editor))
                    editLibro.alpha = 1.0f
                    txtEstado.text = "Cargado: $nombre (${texto.length} caracteres)"
                    Toast.makeText(this, "Libro cargado correctamente", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    val msg = e.message ?: "archivo no soportado"
                    txtEstado.text = "Error al cargar: $msg"
                    Toast.makeText(this, "No se pudo leer el archivo: $msg", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun puntoDeInicio(totalLength: Int): Int {
        if (!chkDesdeCursor.isChecked) return 0
        val currentSel = editLibro.selectionStart
        val candidate = if (currentSel >= 0) currentSel else lastCursorPos
        lastCursorPos = candidate.coerceIn(0, totalLength)
        return lastCursorPos
    }

    private fun reproducir() {
        if (!ttsReady) {
            Toast.makeText(this, "Motor de voz aún no listo", Toast.LENGTH_SHORT).show()
            return
        }
        val full = editLibro.text.toString()
        if (full.isBlank()) {
            Toast.makeText(this, "Escribe o carga un libro primero", Toast.LENGTH_SHORT).show()
            return
        }

        val inicio = resumeCharOffset?.coerceIn(0, full.length) ?: puntoDeInicio(full.length)
        resumeCharOffset = null

        val offsets = dividirEnOraciones(full.substring(inicio))
        sentences = offsets.map { Sentence(inicio + it.first, it.second) }
        if (sentences.isEmpty()) return

        aplicarVozPorIndice(spnVoz.selectedItemPosition)
        tts.stop()

        playing = true
        lastSentenceIndex = -1
        actualizarBotones()

        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {
                val i = id?.removePrefix("s")?.toIntOrNull() ?: return
                lastSentenceIndex = i
                sentences.getOrNull(i)?.let { s ->
                    lastCursorPos = s.start.coerceIn(0, editLibro.text.length)
                }
                runOnUiThread { resaltar(i) }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) {}

            override fun onDone(id: String?) {
                val i = id?.removePrefix("s")?.toIntOrNull() ?: return
                if (i >= sentences.size - 1) {
                    runOnUiThread {
                        playing = false
                        resumeCharOffset = null
                        limpiarResaltado()
                        actualizarBotones()
                        txtEstado.text = "Lectura finalizada"
                    }
                }
            }
        })

        sentences.forEachIndexed { i, s ->
            tts.speak(s.text, TextToSpeech.QUEUE_ADD, null, "s$i")
        }
    }

    private fun pausarLectura() {
        if (!playing) return
        val nextIdx = if (lastSentenceIndex >= 0) lastSentenceIndex + 1 else 0
        val nextStart = sentences.getOrNull(nextIdx)?.start ?: lastCursorPos
        resumeCharOffset = nextStart.coerceIn(0, editLibro.text.length)
        lastCursorPos = resumeCharOffset!!

        tts.stop()
        playing = false
        limpiarResaltado()
        actualizarBotones()
        txtEstado.text = "Pausado en posición $resumeCharOffset. Pulsa Continuar."
    }

    private fun detenerLectura() {
        if (::tts.isInitialized) tts.stop()
        playing = false
        resumeCharOffset = null
        lastSentenceIndex = -1
        limpiarResaltado()
        actualizarBotones()
    }

    private fun actualizarBotones() {
        btnPlay.isEnabled = !playing && !generatingAudio
        btnPausar.isEnabled = playing
        btnDetener.isEnabled = playing
        btnCrearAudiolibro.isEnabled = !generatingAudio
        btnPlay.text = if (resumeCharOffset != null && !playing) "Continuar ▶" else "Reproducir ▶"
    }

    private fun resaltar(i: Int) {
        val spannable = editLibro.text as? Spannable ?: return
        limpiarResaltado()
        val s = sentences.getOrNull(i) ?: return
        val start = s.start.coerceIn(0, spannable.length)
        val end = (s.start + s.text.length).coerceIn(start, spannable.length)
        if (end > start) {
            spannable.setSpan(
                BackgroundColorSpan(Color.rgb(255, 224, 71)),
                start,
                end,
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
    }

    private fun limpiarResaltado() {
        val spannable = editLibro.text as? Spannable ?: return
        spannable.getSpans(0, spannable.length, BackgroundColorSpan::class.java)
            .forEach { spannable.removeSpan(it) }
    }

    private fun dividirEnOraciones(text: String): List<Pair<Int, String>> {
        val re = Regex("[^.!?\n]+[.!?\n]*\\s*")
        val lista = re.findAll(text).map { it.range.first to it.value }.toMutableList()
        if (lista.isEmpty() && text.isNotBlank()) lista.add(0 to text)
        return lista
    }

    private fun confirmarAudiolibro() {
        if (!ttsReady || generatingAudio) {
            Toast.makeText(this, "Espera a que el motor de voz esté listo", Toast.LENGTH_SHORT).show()
            return
        }
        val full = editLibro.text.toString()
        if (full.isBlank()) {
            Toast.makeText(this, "Escribe o carga un libro primero", Toast.LENGTH_SHORT).show()
            return
        }

        val inicio = puntoDeInicio(full.length)
        val def = "audiolibro_" + SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
        val input = EditText(this).apply {
            setText(def)
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_editor))
            setBackgroundColor(ContextCompat.getColor(this@MainActivity, R.color.bg_editor))
        }

        AlertDialog.Builder(this)
            .setTitle("Crear audiolibro (WAV)")
            .setMessage(
                if (chkDesdeCursor.isChecked)
                    "Se convertirá el texto desde la posición $inicio hasta el final."
                else
                    "Se convertirá todo el texto desde el inicio."
            )
            .setView(input)
            .setPositiveButton("Crear") { _, _ ->
                val nombre = input.text.toString().trim().ifBlank { def }
                    .replace(Regex("[^A-Za-z0-9_\\-áéíóúÁÉÍÓÚñÑ ]"), "")
                crearAudiolibro(full, inicio, nombre)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun crearAudiolibro(full: String, inicio: Int, nombre: String) {
        val dir = getExternalFilesDir("Audiobooks") ?: filesDir
        val out = File(dir, "$nombre.wav")

        detenerLectura()
        generatingAudio = true
        actualizarBotones()
        pbAudiolibro.visibility = ProgressBar.VISIBLE
        pbAudiolibro.progress = 0
        txtEstado.text = "Creando audiolibro desde carácter $inicio..."

        val maker = AudiobookMaker(
            tts = tts,
            voice = selectedVoice,
            pitch = sliderTono.value,
            speechRate = sliderVelocidad.value,
            onProgress = { hecho, total ->
                runOnUiThread {
                    pbAudiolibro.max = total
                    pbAudiolibro.progress = hecho
                    txtEstado.text = "Creando audiolibro... $hecho/$total"
                }
            },
            onFinished = { f ->
                runOnUiThread {
                    generatingAudio = false
                    pbAudiolibro.visibility = ProgressBar.GONE
                    actualizarBotones()
                    val copiado = copiarAMusica(f)
                    txtEstado.text = "Audiolibro guardado en:\n${f.absolutePath}" +
                        (if (copiado) "\nTambién en Música/Audiolibros" else "")
                    Toast.makeText(this, "Audiolibro creado", Toast.LENGTH_LONG).show()
                }
            },
            onError = { msg ->
                runOnUiThread {
                    generatingAudio = false
                    pbAudiolibro.visibility = ProgressBar.GONE
                    actualizarBotones()
                    txtEstado.text = msg
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                }
            }
        )
        maker.start(full.substring(inicio), out)
    }

    private fun copiarAMusica(f: File): Boolean {
        if (Build.VERSION.SDK_INT < 29) return false
        return try {
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, f.name)
                put(MediaStore.Audio.Media.MIME_TYPE, "audio/wav")
                put(MediaStore.Audio.Media.RELATIVE_PATH, Environment.DIRECTORY_MUSIC + "/Audiolibros")
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
                ?: return false
            contentResolver.openOutputStream(uri)?.use { out ->
                f.inputStream().use { it.copyTo(out) }
            }
            values.clear()
            values.put(MediaStore.Audio.Media.IS_PENDING, 0)
            contentResolver.update(uri, values, null, null)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun simpleSelected(onSelect: (Int) -> Unit): AdapterView.OnItemSelectedListener =
        object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(
                p: AdapterView<*>?,
                v: View?,
                pos: Int,
                id: Long
            ) = onSelect(pos)

            override fun onNothingSelected(p: AdapterView<*>?) {}
        }

    private fun actualizarEtiquetas() {
        txtTono.text = "Tono (graves/agudas): %.2f".format(sliderTono.value)
        txtVelocidad.text = "Velocidad: %.2f".format(sliderVelocidad.value)
    }

    override fun onDestroy() {
        if (::tts.isInitialized) {
            tts.stop()
            tts.shutdown()
        }
        super.onDestroy()
    }
}
