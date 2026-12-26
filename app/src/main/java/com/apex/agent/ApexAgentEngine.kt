package com.apex.agent

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

class ApexAgentEngine(private val context: Context) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var recognizer: SpeechRecognizer? = null
    private var loopJob: Job? = null
    private val maxSteps = 15
    fun listenByVoice() {
        mainHandler.post {
            if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                ApexOverlayService.updateStatus("Voice unavailable")
                return@post
            }
            recognizer?.destroy()
            recognizer = SpeechRecognizer.createSpeechRecognizer(context).apply {
                setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {
                        ApexOverlayService.updateStatus("Listening…")
                    }
                    override fun onResults(results: Bundle?) {
                        val spoken = results
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()
                        if (!spoken.isNullOrBlank()) {
                            runGoal(spoken)
                        } else {
                            ApexOverlayService.updateStatus("Tap pill to speak")
                        }
                    }
                    override fun onError(error: Int) {
                        ApexOverlayService.updateStatus("Tap pill to speak")
                    }
                    override fun onBeginningOfSpeech() = Unit
                    override fun onRmsChanged(rmsdB: Float) = Unit
                    override fun onBufferReceived(buffer: ByteArray?) = Unit
                    override fun onEndOfSpeech() = Unit
                    override fun onPartialResults(partialResults: Bundle?) = Unit
                    override fun onEvent(eventType: Int, params: Bundle?) = Unit
                })
            }
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
            recognizer?.startListening(intent)
        }
    }
    fun runGoal(goal: String) {
        loopJob?.cancel()
        loopJob = scope.launch {
            val service = ApexAccessibilityService.instance
            if (service == null) {
                ApexOverlayService.updateStatus("Enable Accessibility")
                return@launch
            }
            for (step in 1..maxSteps) {
                if (service.isProtectedScreen()) {
                    ApexOverlayService.updateStatus("Paused (protected)")
                    return@launch
                }
                ApexOverlayService.updateStatus("Step $step/$maxSteps…")
                val elements = service.readScreenElements()
                val action = decideNextAction(goal, elements, service)
                if (!executeAction(service, elements, action)) return@launch
                if (action is AgentAction.Done) {
                    ApexOverlayService.updateStatus(action.summary.take(26))
                    return@launch
                }
                delay(750L)
            }
            ApexOverlayService.updateStatus("Step limit reached")
        }
    }

    private fun decideNextAction(
        goal: String,
        elements: List<UiNodeItem>,
        service: ApexAccessibilityService
    ): AgentAction {
        val prefs = context.getSharedPreferences("apex_prefs", Context.MODE_PRIVATE)
        val endpoint = prefs.getString("api_url", "").orEmpty().trim()
        val apiKey = prefs.getString("api_key", "").orEmpty().trim()
        val model = prefs.getString("model", "gpt-4o-mini").orEmpty().trim()

        if (endpoint.isNotEmpty() && apiKey.isNotEmpty()) {
            var screenshotB64: String? = null
            if (elements.size < 3) {
                val lock = Object()
                synchronized(lock) {
                    service.captureVisualFallback { bmp ->
                        if (bmp != null) {
                            val out = ByteArrayOutputStream()
                            bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 60, out)
                            screenshotB64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                        }
                        synchronized(lock) { lock.notifyAll() }
                    }
                    lock.wait(2000L)
                }
            }
            callModelEndpoint(endpoint, apiKey, model, goal, elements, screenshotB64)?.let {
                return it
            }
        }

        val lower = goal.lowercase().trim()
        return when {
            lower.startsWith("open ") -> AgentAction.OpenApp(goal.substring(5).trim())
            lower.contains("scroll up") -> AgentAction.Scroll("up")
            lower.contains("scroll") -> AgentAction.Scroll("down")
            lower == "back" || lower.contains("go back") -> AgentAction.Back
            lower == "home" || lower.contains("go home") -> AgentAction.Home
            else -> {
                val hit = elements.firstOrNull { lower.contains(it.label.lowercase()) }
                if (hit != null) AgentAction.Tap(hit.id)
                else AgentAction.Done("Ready — tap pill")
            }
        }
    }
    private fun executeAction(
        service: ApexAccessibilityService,
        elements: List<UiNodeItem>,
        action: AgentAction
    ): Boolean {
        return when (action) {
            is AgentAction.Tap -> {
                val target = elements.firstOrNull { it.id == action.id } ?: return true
                ApexOverlayService.highlightBounds(target.bounds)
                if (service.isSensitiveLabel(target.label)) {
                    ApexOverlayService.promptConfirm(target.label) {
                        service.tapBounds(target.bounds)
                    }
                    return false
                }
                service.tapBounds(target.bounds)
                true
            }
            is AgentAction.Type -> {
                val target = elements.firstOrNull { it.id == action.id } ?: return true
                ApexOverlayService.highlightBounds(target.bounds)
                service.typeIntoBounds(target.bounds, action.text)
                true
            }
            is AgentAction.Scroll -> {
                service.scrollScreen(action.direction)
                true
            }
            is AgentAction.OpenApp -> {
                val pm = context.packageManager
                val apps = pm.getInstalledApplications(0)
                val pkg = apps.firstOrNull {
                    pm.getApplicationLabel(it).toString().contains(action.appName, ignoreCase = true)
                }?.packageName
                pkg?.let {
                    pm.getLaunchIntentForPackage(it)?.let { launch ->
                        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        context.startActivity(launch)
                    }
                }
                false
            }
            AgentAction.Back -> {
                service.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
                true
            }
            AgentAction.Home -> {
                service.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME)
                false
            }
            is AgentAction.Done -> true
        }
    }
    private fun callModelEndpoint(
        endpoint: String,
        apiKey: String,
        model: String,
        goal: String,
        elements: List<UiNodeItem>,
        screenshotB64: String?
    ): AgentAction? = runCatching {
        val listText = elements.joinToString("\n") {
            "${it.id}: ${it.label} (clickable=${it.clickable}, editable=${it.editable})"
        }
        val prompt = buildString {
            append("Goal: $goal\nElements:\n$listText\n")
            if (screenshotB64 != null) append("Screenshot attached (base64 JPEG).\n")
            append("Reply with JSON only: {\"action\":\"tap|type|scroll|back|home|done\",\"id\":1,\"text\":\"\",\"direction\":\"down\",\"summary\":\"Done\"}")
        }
        val body = JSONObject().apply {
            put("model", model)
            put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", prompt)))
        }
        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 10000
            readTimeout = 15000
            doOutput = true
            setRequestProperty("Authorization", "Bearer $apiKey")
            setRequestProperty("Content-Type", "application/json")
        }
        conn.outputStream.use { it.write(body.toString().toByteArray()) }
        val raw = conn.inputStream.bufferedReader().readText()
        val content = JSONObject(raw)
            .getJSONArray("choices")
            .getJSONObject(0)
            .getJSONObject("message")
            .getString("content")
            .trim()
        val json = JSONObject(content)
        when (json.optString("action")) {
            "tap" -> AgentAction.Tap(json.optInt("id"))
            "type" -> AgentAction.Type(json.optInt("id"), json.optString("text"))
            "scroll" -> AgentAction.Scroll(json.optString("direction", "down"))
            "back" -> AgentAction.Back
            "home" -> AgentAction.Home
            else -> AgentAction.Done(json.optString("summary", "Done"))
        }
    }.getOrNull()

    fun stop() {
        loopJob?.cancel()
        mainHandler.post {
            recognizer?.destroy()
            recognizer = null
        }
    }
}
