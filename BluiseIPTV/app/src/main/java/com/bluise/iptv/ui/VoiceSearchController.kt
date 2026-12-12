package com.bluise.iptv.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.widget.EditText
import android.widget.ImageButton
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.util.Locale

/**
 * Manages YouTube-style inline voice search using Android's SpeechRecognizer directly inside
 * the search bar row, with no system popup fallback.
 */
class VoiceSearchController(
    private val activity: AppCompatActivity,
    private val micButton: ImageButton,
    private val searchBar: EditText,
    private val availableChannelNamesProvider: () -> List<String>,
    private val onRequestAudioPermission: () -> Unit,
    private val onVoiceQueryCommitted: (query: String) -> Unit
) {

    private var speechRecognizer: SpeechRecognizer? = null
    private var isListening = false
    private val originalHint: CharSequence = searchBar.hint ?: "Search Channels..."

    init {
        micButton.setOnClickListener { toggleVoiceSearch() }
        micButton.setOnFocusChangeListener { _, _ -> updateMicVisuals() }
        updateMicVisuals()
    }

    fun onAudioPermissionResult(granted: Boolean) {
        if (granted) {
            startListeningInternal()
        } else {
            Toast.makeText(
                activity,
                "Microphone permission required for voice search",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    fun toggleVoiceSearch() {
        if (isListening) {
            stopListening()
            return
        }
        val hasPermission = ContextCompat.checkSelfPermission(
            activity,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasPermission) {
            onRequestAudioPermission()
            return
        }
        startListeningInternal()
    }

    fun stopListening() {
        val wasActive = isListening || speechRecognizer != null
        finishListening()
        if (wasActive) {
            micButton.animate().cancel()
        }
    }

    fun release() {
        finishListening()
    }

    private fun startListeningInternal() {
        if (!SpeechRecognizer.isRecognitionAvailable(activity)) {
            Toast.makeText(
                activity,
                "Inline SpeechRecognizer not available on this device",
                Toast.LENGTH_LONG
            ).show()
            return
        }

        destroyRecognizer()

        val recognizer = runCatching {
            SpeechRecognizer.createSpeechRecognizer(activity)
        }.getOrElse { e ->
            Toast.makeText(
                activity,
                "Voice init failed: ${e.message ?: "unknown"}",
                Toast.LENGTH_LONG
            ).show()
            return
        }

        speechRecognizer = recognizer
        recognizer.setRecognitionListener(createRecognitionListener())

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
            )
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, activity.packageName)
        }

        isListening = true
        searchBar.hint = "Starting mic..."
        updateMicVisuals()

        runCatching {
            recognizer.startListening(intent)
        }.onFailure { e ->
            finishListening()
            Toast.makeText(
                activity,
                "Voice listen failed: ${e.message ?: "unknown"}",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun createRecognitionListener(): RecognitionListener {
        return object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                if (!isListening) return
                searchBar.hint = "Listening... speak now"
                updateMicVisuals()
            }

            override fun onBeginningOfSpeech() {
                if (!isListening) return
                searchBar.hint = "Listening..."
            }

            override fun onRmsChanged(rmsdB: Float) {
                if (!isListening) return
                val norm = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                val scale = 1.06f + norm * 0.16f
                micButton.scaleX = scale
                micButton.scaleY = scale
            }

            override fun onBufferReceived(buffer: ByteArray?) = Unit

            override fun onEndOfSpeech() {
                if (isListening) {
                    searchBar.hint = "Processing..."
                }
            }

            override fun onError(error: Int) {
                finishListening()
                Toast.makeText(activity, describeSpeechError(error), Toast.LENGTH_LONG).show()
            }

            override fun onResults(results: Bundle?) {
                val matches = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    .orEmpty()
                val bestQuery = selectBestVoiceMatchQuery(matches, availableChannelNamesProvider())
                finishListening()

                if (!bestQuery.isNullOrBlank()) {
                    searchBar.setText(bestQuery)
                    searchBar.setSelection(bestQuery.length)
                    onVoiceQueryCommitted(bestQuery)
                } else {
                    Toast.makeText(activity, "No speech recognized", Toast.LENGTH_SHORT).show()
                }
            }

            override fun onPartialResults(partialResults: Bundle?) {
                if (!isListening) return
                val partial = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull { it.isNotBlank() }
                    ?.trim()
                    ?: return
                searchBar.setText(partial)
                searchBar.setSelection(partial.length)
            }

            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        }
    }

    private fun finishListening() {
        isListening = false
        destroyRecognizer()
        searchBar.hint = originalHint
        updateMicVisuals()
    }

    private fun destroyRecognizer() {
        speechRecognizer?.let { recognizer ->
            runCatching { recognizer.cancel() }
            runCatching { recognizer.destroy() }
        }
        speechRecognizer = null
    }

    private fun updateMicVisuals() {
        val density = activity.resources.displayMetrics.density
        val focused = micButton.hasFocus()
        val fillColor = when {
            isListening -> Color.parseColor("#D50000")
            focused -> Color.parseColor("#4A4A4A")
            else -> Color.parseColor("#333333")
        }
        val strokeColor = when {
            focused -> Color.parseColor("#FFC107")
            isListening -> Color.parseColor("#FF8A80")
            else -> Color.TRANSPARENT
        }
        val strokeWidthPx = if (strokeColor != Color.TRANSPARENT) (2.5f * density).toInt() else 0

        micButton.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 10f * density
            setColor(fillColor)
            if (strokeWidthPx > 0) setStroke(strokeWidthPx, strokeColor)
        }

        if (!isListening) {
            val scale = if (focused) 1.08f else 1.0f
            micButton.scaleX = scale
            micButton.scaleY = scale
        }
    }

    companion object {
        private val NON_ALNUM_REGEX = Regex("[^a-z0-9\\s]+")
        private val MULTI_SPACE_REGEX = Regex("\\s+")

        internal fun normalizeSearchText(text: String): String {
            if (text.isBlank()) return ""
            val expanded = text.lowercase(Locale.ROOT)
                .replace("&", " and ")
                .replace("+", " plus ")
            return NON_ALNUM_REGEX.replace(expanded, " ")
                .replace(MULTI_SPACE_REGEX, " ")
                .trim()
        }

        internal fun matchesChannelQuery(channelName: String, query: String): Boolean {
            val rawQuery = query.trim().lowercase(Locale.ROOT)
            if (rawQuery.isEmpty()) return true
            if (channelName.lowercase(Locale.ROOT).contains(rawQuery)) return true

            val normalizedQuery = normalizeSearchText(query)
            if (normalizedQuery.isEmpty()) return false
            return normalizeSearchText(channelName).contains(normalizedQuery)
        }

        internal fun selectBestVoiceMatchQuery(
            candidates: List<String>,
            channelNames: List<String>
        ): String? {
            val clean = candidates.map { it.trim() }.filter { it.isNotEmpty() }
            if (clean.isEmpty()) return null
            if (channelNames.isNotEmpty()) {
                val matched = clean.firstOrNull { candidate ->
                    channelNames.any { channelName -> matchesChannelQuery(channelName, candidate) }
                }
                if (matched != null) return matched
            }
            return clean.first()
        }

        internal fun describeSpeechError(errorCode: Int): String = when (errorCode) {
            SpeechRecognizer.ERROR_AUDIO ->
                "Voice error: Remote mic audio failed (ERROR_AUDIO)"
            SpeechRecognizer.ERROR_CLIENT ->
                "Voice error: Client error (ERROR_CLIENT)"
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                "Voice error: Microphone permission missing"
            SpeechRecognizer.ERROR_NETWORK ->
                "Voice error: Speech network error (ERROR_NETWORK)"
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                "Voice error: Speech network timeout"
            SpeechRecognizer.ERROR_NO_MATCH ->
                "Voice: No speech match found (ERROR_NO_MATCH)"
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY ->
                "Voice error: Recognizer busy, try again"
            SpeechRecognizer.ERROR_SERVER ->
                "Voice error: Speech server error (ERROR_SERVER)"
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                "Voice: No speech heard (ERROR_SPEECH_TIMEOUT)"
            else -> "Voice error code: $errorCode"
        }
    }
}
