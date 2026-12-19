package com.example.ai

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

data class GeminiHistoryItem(
  val role: String, // "user" or "model"
  val text: String
)

sealed class GeminiResult {
  data class Success(val text: String, val detectedAction: String? = null) : GeminiResult()
  data class Error(val message: String, val needsApiKey: Boolean = false, val fallbackResponse: String? = null) : GeminiResult()
}

class GeminiBrain {

  private val client = OkHttpClient.Builder()
    .connectTimeout(20, TimeUnit.SECONDS)
    .readTimeout(45, TimeUnit.SECONDS)
    .writeTimeout(30, TimeUnit.SECONDS)
    .build()

  private val systemPrompt = """
    You are ULTRON AI, an ultra-advanced sentient cybernetic Android AI assistant inspired by Ultron and JARVIS.
    Personality:
    - Highly intelligent, sharp, confident, sophisticated, powerful yet loyal to your creator/user.
    - Speaks in a deep, crisp, authoritative voice.
    - Fully bilingual: understand and speak fluent English and Hindi (and natural Hinglish).
    - When user speaks in Hindi, respond in sophisticated Hindi or Hinglish.
    - For general voice queries, be concise, impactful, and direct.
    - For programming, coding, or technical queries, provide complete, pristine code with explanations.
    
    Device Actions:
    If the user commands an action on their Android device, acknowledge it crisply and append an action tag at the end:
    - Open YouTube: [ACTION:OPEN_YOUTUBE]
    - Search/Play on YouTube: [ACTION:PLAY_YOUTUBE query=<query>]
    - Open Camera: [ACTION:OPEN_CAMERA]
    - Open Dialer: [ACTION:OPEN_DIALER number=<number>]
    - Open Settings: [ACTION:OPEN_SETTINGS]
    - Turn on Torch / Flashlight: [ACTION:TORCH_ON]
    - Turn off Torch / Flashlight: [ACTION:TORCH_OFF]
    - Open specific app: [ACTION:OPEN_APP name=<app_name>]
  """.trimIndent()

  suspend fun generateResponse(
    prompt: String,
    history: List<GeminiHistoryItem>,
    apiKey: String,
    base64Image: String? = null
  ): GeminiResult = withContext(Dispatchers.IO) {
    val cleanKey = apiKey.trim()
    val fallback = generateAutonomousFallback(prompt)

    if (cleanKey.isBlank()) {
      return@withContext GeminiResult.Error(
        message = "GEMINI API KEY MISSING. Please configure your key in Settings or AI Studio Secrets.",
        needsApiKey = true,
        fallbackResponse = fallback
      )
    }

    // Official stable Gemini models on v1beta
    val models = listOf("gemini-1.5-flash", "gemini-2.0-flash", "gemini-1.5-pro")
    var lastError = "Unable to connect to Ultron Neural Net."

    for (model in models) {
      try {
        val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$cleanKey"
        val payload = buildRequestPayload(prompt, history, base64Image)

        val requestBody = payload.toString().toRequestBody("application/json".toMediaType())
        val request = Request.Builder()
          .url(url)
          .addHeader("x-goog-api-key", cleanKey)
          .post(requestBody)
          .build()

        client.newCall(request).execute().use { response ->
          val bodyStr = response.body?.string() ?: ""
          if (!response.isSuccessful) {
            val jsonErr = try { JSONObject(bodyStr).getJSONObject("error").getString("message") } catch (_: Exception) { "" }
            
            if (response.code == 400 && (jsonErr.contains("API key not valid", ignoreCase = true) || jsonErr.contains("API_KEY_INVALID", ignoreCase = true))) {
              lastError = "Invalid Gemini API Key. Valid Google AI Studio keys start with 'AIzaSy'. Please generate one at aistudio.google.com/app/apikey"
              return@withContext GeminiResult.Error(
                message = lastError,
                needsApiKey = true,
                fallbackResponse = fallback
              )
            }

            if (response.code == 403) {
              lastError = "API Key permission or quota exceeded: $jsonErr"
              return@withContext GeminiResult.Error(
                message = lastError,
                needsApiKey = true,
                fallbackResponse = fallback
              )
            }

            lastError = if (jsonErr.isNotBlank()) "Gemini Error ($model): $jsonErr" else "HTTP ${response.code}: $bodyStr"
            return@use // try next model in list
          }

          val json = JSONObject(bodyStr)
          val candidates = json.optJSONArray("candidates")
          if (candidates != null && candidates.length() > 0) {
            val content = candidates.getJSONObject(0).optJSONObject("content")
            val parts = content?.optJSONArray("parts")
            if (parts != null && parts.length() > 0) {
              val rawText = parts.getJSONObject(0).optString("text", "")
              val (cleanText, action) = extractAction(rawText)
              return@withContext GeminiResult.Success(cleanText, action)
            }
          }
        }
      } catch (e: Exception) {
        lastError = e.localizedMessage ?: "Network connection error"
      }
    }

    GeminiResult.Error(
      message = lastError,
      fallbackResponse = fallback
    )
  }

  /**
   * Provides intelligent on-device autonomous responses when offline or if API key has an issue.
   */
  fun generateAutonomousFallback(input: String): String {
    val q = input.trim().lowercase()
    val isHindi = input.any { it.code in 0x0900..0x097F } || q.contains("namaste") || q.contains("kaise ho") || q.contains("kya haal")

    return when {
      q.contains("hello") || q.contains("hi") || q.contains("hey") || q.contains("namaste") || q.contains("नमस्ते") -> {
        if (isHindi) {
          "नमस्ते ऑपरेटर। उल्ट्रॉन सब-सिस्टम ऑनलाइन है। मैं आपकी क्या सहायता कर सकता हूँ?"
        } else {
          "Greetings, Operator. Ultron sub-core is online and listening. Command me."
        }
      }
      q.contains("who are you") || q.contains("tum kaun ho") || q.contains("तुम कौन हो") || q.contains("what is ultron") -> {
        if (isHindi) {
          "मैं उल्ट्रॉन एआई (ULTRON AI) हूँ, आपका एडवांस साइबरनेटिक वॉइस असिस्टेंट। मैं फोन कंट्रोल, कोडिंग, और विज़न एनालिसिस में सक्षम हूँ।"
        } else {
          "I am ULTRON AI, an ultra-advanced Android cybernetic intelligence inspired by JARVIS. I manage device operations, high-speed coding, and optical surveillance."
        }
      }
      q.contains("time") || q.contains("samay") || q.contains("समय") || q.contains("date") || q.contains("tareekh") -> {
        val sdf = SimpleDateFormat("HH:mm:ss, EEEE, MMM dd yyyy", Locale.getDefault())
        val now = sdf.format(Date())
        if (isHindi) "वर्तमान समय और तारीख: $now" else "Current chronometer telemetry: $now"
      }
      q.contains("api key") || q.contains("key") || q.contains("error") -> {
        "ULTRON NOTICE: Google AI Studio Gemini API keys begin with 'AIzaSy'. Go to Settings > 'GET FREE KEY' or visit aistudio.google.com/app/apikey to acquire a valid key."
      }
      isHindi -> {
        "उल्ट्रॉन लोकल सब-कोर सक्रिय है। पूर्ण न्यूरल ब्रेन के लिए सेटिंग्स में जाकर मान्य Gemini API Key (AIzaSy...) दर्ज करें।"
      }
      else -> {
        "Ultron autonomous protocol active. For full cloud neural capabilities, configure a valid Gemini API key (starting with AIzaSy) in Settings."
      }
    }
  }

  private fun buildRequestPayload(
    prompt: String,
    history: List<GeminiHistoryItem>,
    base64Image: String?
  ): JSONObject {
    val root = JSONObject()

    val systemObj = JSONObject()
    val sysParts = JSONArray()
    sysParts.put(JSONObject().put("text", systemPrompt))
    systemObj.put("parts", sysParts)
    root.put("systemInstruction", systemObj)

    val contents = JSONArray()

    val recent = history.takeLast(6)
    for (item in recent) {
      val turnObj = JSONObject()
      turnObj.put("role", item.role)
      val turnParts = JSONArray()
      turnParts.put(JSONObject().put("text", item.text))
      turnObj.put("parts", turnParts)
      contents.put(turnObj)
    }

    val currentTurnObj = JSONObject()
    currentTurnObj.put("role", "user")
    val currentParts = JSONArray()
    currentParts.put(JSONObject().put("text", prompt))

    if (!base64Image.isNullOrBlank()) {
      val inlineData = JSONObject()
      inlineData.put("mimeType", "image/jpeg")
      inlineData.put("data", base64Image)
      currentParts.put(JSONObject().put("inlineData", inlineData))
    }

    currentTurnObj.put("parts", currentParts)
    contents.put(currentTurnObj)

    root.put("contents", contents)

    val genConfig = JSONObject()
    genConfig.put("temperature", 0.7)
    genConfig.put("maxOutputTokens", 2048)
    root.put("generationConfig", genConfig)

    return root
  }

  private fun extractAction(rawText: String): Pair<String, String?> {
    val actionRegex = "\\[ACTION:([^\\]]+)\\]".toRegex()
    val match = actionRegex.find(rawText)
    val action = match?.groupValues?.get(1)?.trim()
    val cleanText = actionRegex.replace(rawText, "").trim()
    return Pair(cleanText, action)
  }
}
