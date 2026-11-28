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
                        txtEstado.text = "Cursor listo en carácter \$lastCursorPos"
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
                    startActivity(Intent(TextToSpeech.ACTION_INSTALL_TTS_DATA))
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
            "\${v.name} · $loc$netFlag"
        }

        runOnUiThread {
            spnVoz.adapter = android.widget.ArrayAdapter(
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
            3 -> { sliderTono.value
