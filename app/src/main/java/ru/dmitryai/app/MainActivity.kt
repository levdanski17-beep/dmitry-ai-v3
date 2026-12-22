package ru.dmitryai.app

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Photo
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    background = Color(0xFF0B1220),
                    surface = Color(0xFF151F33),
                    primary = Color(0xFF2F80FF)
                )
            ) {
                App()
            }
        }
    }
}

data class ChatMessage(
    val fromUser: Boolean,
    val text: String,
    val image: Bitmap? = null
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun App() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("dmitry", Context.MODE_PRIVATE) }
    var apiKey by remember { mutableStateOf(prefs.getString("gemini_key", "") ?: "") }
    var model by remember { mutableStateOf(prefs.getString("gemini_model", "gemini-3.5-flash-lite") ?: "gemini-3.5-flash-lite") }
    var ttsEnabled by remember { mutableStateOf(prefs.getBoolean("tts_enabled", true)) }
    var allowProfanity by remember { mutableStateOf(prefs.getBoolean("allow_profanity", false)) }
    var showSettings by remember { mutableStateOf(false) }
    val messages = remember { mutableStateListOf<ChatMessage>() }
    var input by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    var apiError by remember { mutableStateOf<String?>(null) }
    var lastFailedPrompt by remember { mutableStateOf<String?>(null) }
    var showImageDialog by remember { mutableStateOf(false) }
    var imagePrompt by remember { mutableStateOf("") }

    val ttsRef = remember { mutableStateOf<TextToSpeech?>(null) }
    DisposableEffect(Unit) {
        var engine: TextToSpeech? = null
        engine = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val res = engine?.setLanguage(Locale("ru", "RU"))
                if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                    engine?.language = Locale.getDefault()
                }
                engine?.setSpeechRate(1.05f)
                ttsRef.value = engine
            }
        }
        onDispose {
            engine?.stop()
            engine?.shutdown()
        }
    }

    val speechLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val results = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
        if (!results.isNullOrEmpty()) input = results[0]
    }

    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        if (messages.isEmpty()) {
            messages.add(
                ChatMessage(
                    fromUser = false,
                    text = if (apiKey.isBlank())
                        "Привет! Я Дмитрий AI. Чтобы я заработал, открой настройки (шестерёнка справа сверху) и вставь бесплатный ключ Google AI Studio. Получить его можно на aistudio.google.com/apikey — карта не нужна."
                    else
                        "Привет! Я Дмитрий AI. Спроси что угодно — найду информацию в интернете, нарисую картинку или просто поболтаю."
                )
            )
        }
    }

    fun send(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty() || sending) return
        messages.add(ChatMessage(true, trimmed))
        input = ""
        apiError = null
        lastFailedPrompt = trimmed
        sending = true
        scope.launch {
            val result = withContext(Dispatchers.IO) { askGemini(apiKey, model, allowProfanity, messages.toList()) }
            sending = false
            if (result.error != null) {
                apiError = result.error
            } else {
                val answer = result.text
                messages.add(ChatMessage(false, answer))
                lastFailedPrompt = null
                if (ttsEnabled) ttsRef.value?.speak(answer, TextToSpeech.QUEUE_FLUSH, null, "dmitry")
            }
        }
    }

    fun generateImage(prompt: String) {
        val p = prompt.trim()
        if (p.isEmpty()) return
        messages.add(ChatMessage(true, "Нарисуй: $p"))
        sending = true
        scope.launch {
            val url = "https://image.pollinations.ai/prompt/" +
                URLEncoder.encode(p, "UTF-8") +
                "?width=1024&height=1024&nologo=true&seed=" + System.currentTimeMillis()
            val bmp = withContext(Dispatchers.IO) { loadBitmap(url) }
            if (bmp != null) messages.add(ChatMessage(false, "", bmp))
            else messages.add(ChatMessage(false, "Не получилось загрузить картинку. Проверь интернет и попробуй ещё раз."))
            sending = false
        }
    }

    if (showSettings) {
        SettingsScreen(
            apiKey = apiKey,
            model = model,
            ttsEnabled = ttsEnabled,
            allowProfanity = allowProfanity,
            onApiKeyChange = { apiKey = it },
            onModelChange = { model = it },
            onTtsChange = { ttsEnabled = it },
            onAllowProfanityChange = { allowProfanity = it },
            onSave = {
                prefs.edit()
                    .putString("gemini_key", apiKey)
                    .putString("gemini_model", model)
                    .putBoolean("tts_enabled", ttsEnabled)
                    .putBoolean("allow_profanity", allowProfanity)
                    .apply()
                showSettings = false
            },
            onTestVoice = {
                ttsRef.value?.speak("Привет! Я Дмитрий AI. Так звучит мой голос.", TextToSpeech.QUEUE_FLUSH, null, "test")
            },
            onClearHistory = {
                messages.clear()
                messages.add(ChatMessage(false, "История очищена. О чём поговорим?"))
            },
            onBack = { showSettings = false }
        )
        return
    }

    Scaffold(
        containerColor = Color(0xFF0B1220),
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Color(0xFF1E293B)).padding(horizontal = 4.dp, vertical = 3.dp)) {
                        Image(
                            painter = painterResource(R.drawable.ic_launcher_photo),
                            contentDescription = null,
                            modifier = Modifier.size(38.dp).clip(CircleShape),
                            contentScale = ContentScale.Crop
                        )
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text("Дмитрий AI", fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                            Text(
                                if (apiKey.isBlank()) "Ключ не задан" else "Онлайн • Gemini",
                                fontSize = 11.sp,
                                color = Color(0xFF8FA3C8)
                            )
                        }
                    }
                },
                actions = {
                    IconButton(onClick = { showSettings = true }) {
                        Icon(Icons.Filled.Settings, contentDescription = "Настройки", tint = Color.White)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color(0xFF0B1220),
                    titleContentColor = Color.White
                )
            )
        },
        bottomBar = {
            Surface(color = Color(0xFF111C2E), modifier = Modifier.navigationBarsPadding().imePadding(), tonalElevation = 6.dp) {
                Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp)) {
                    if (apiError != null) {
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color(0xFF4A2025)).padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(apiError.orEmpty(), color = Color(0xFFFFD6D6), fontSize = 12.sp, modifier = Modifier.weight(1f))
                            TextButton(onClick = { apiError = null; lastFailedPrompt?.let { send(it) } }) { Text("Повторить", color = Color.White) }
                            IconButton(onClick = { apiError = null }, modifier = Modifier.size(44.dp)) { Text("×", color = Color.White, fontSize = 22.sp) }
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                    if (sending) {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth().height(2.dp),
                            color = Color(0xFF2F80FF),
                            trackColor = Color(0xFF1A2438)
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { showImageDialog = true }, enabled = !sending) {
                            Icon(Icons.Filled.Photo, contentDescription = "Картинка", tint = Color.White)
                        }
                        IconButton(
                            onClick = {
                                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
                                    putExtra(RecognizerIntent.EXTRA_PROMPT, "Скажи запрос…")
                                }
                                try { speechLauncher.launch(intent) } catch (_: Exception) {}
                            },
                            enabled = !sending
                        ) {
                            Icon(Icons.Filled.Mic, contentDescription = "Голос", tint = Color.White)
                        }
                        OutlinedTextField(
                            value = input,
                            onValueChange = { input = it },
                            modifier = Modifier.weight(1f),
                            placeholder = { Text("Напиши сообщение…", color = Color(0xFFCBD5E1)) },
                            maxLines = 4,
                            shape = RoundedCornerShape(20.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = Color(0xFF3B82F6),
                                unfocusedBorderColor = Color(0xFF475569),
                                unfocusedContainerColor = Color(0xFF1E293B),
                                focusedContainerColor = Color(0xFF1E293B),
                                focusedTextColor = Color.White,
                                unfocusedTextColor = Color.White,
                                cursorColor = Color(0xFF2F80FF)
                            )
                        )
                        IconButton(onClick = { send(input) }, enabled = !sending && input.isNotBlank()) {
                            Icon(
                                Icons.Filled.Send,
                                contentDescription = "Отправить",
                                tint = if (input.isNotBlank()) Color(0xFF3B82F6) else Color(0xFFCBD5E1)
                            )
                        }
                    }
                }
            }
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            itemsIndexed(messages) { _, msg -> MessageBubble(msg) }
        }
    }

    if (showImageDialog) {
        AlertDialog(
            onDismissRequest = { showImageDialog = false },
            title = { Text("Что нарисовать?") },
            text = {
                OutlinedTextField(
                    value = imagePrompt,
                    onValueChange = { imagePrompt = it },
                    placeholder = { Text("Опиши картинку…") },
                    singleLine = false
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val p = imagePrompt
                    showImageDialog = false
                    imagePrompt = ""
                    generateImage(p)
                }) { Text("Нарисовать") }
            },
            dismissButton = {
                TextButton(onClick = { showImageDialog = false }) { Text("Отмена") }
            }
        )
    }
}

@Composable
fun MessageBubble(msg: ChatMessage) {
    val isUser = msg.fromUser
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 310.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(if (isUser) Color(0xFF1E5BB8) else Color(0xFF1A2438))
                .padding(horizontal = 14.dp, vertical = 10.dp)
        ) {
            if (msg.text.isNotBlank()) {
                Text(msg.text, color = Color(0xFFEAF0FF), fontSize = 15.sp, lineHeight = 21.sp)
            }
            if (msg.image != null) {
                Spacer(Modifier.height(8.dp))
                Image(
                    bitmap = msg.image.asImageBitmap(),
                    contentDescription = null,
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)),
                    contentScale = ContentScale.FillWidth
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    apiKey: String,
    model: String,
    ttsEnabled: Boolean,
    allowProfanity: Boolean,
    onApiKeyChange: (String) -> Unit,
    onModelChange: (String) -> Unit,
    onTtsChange: (Boolean) -> Unit,
    onAllowProfanityChange: (Boolean) -> Unit,
    onSave: () -> Unit,
    onTestVoice: () -> Unit,
    onClearHistory: () -> Unit,
    onBack: () -> Unit
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Настройки") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "Назад")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color(0xFF0B1220),
                    titleContentColor = Color.White,
                    navigationIconContentColor = Color.White
                )
            )
        },
        containerColor = Color(0xFF0B1220)
    ) { padding ->
        Column(modifier = Modifier.padding(padding).padding(16.dp).fillMaxSize()) {
            Text("Ключ Google AI Studio", color = Color.White, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = apiKey,
                onValueChange = onApiKeyChange,
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("AIza…") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White
                )
            )
            Spacer(Modifier.height(4.dp))
            Text("Бесплатно получить: aistudio.google.com/apikey", color = Color(0xFF8FA3C8), fontSize = 12.sp)

            Spacer(Modifier.height(16.dp))
            Text("Модель Gemini", color = Color.White, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = model,
                onValueChange = onModelChange,
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White
                )
            )

            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Озвучивать ответы", color = Color.White, modifier = Modifier.weight(1f))
                Switch(checked = ttsEnabled, onCheckedChange = onTtsChange)
            }

            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Разрешить мат", color = Color.White, modifier = Modifier.weight(1f))
                Switch(checked = allowProfanity, onCheckedChange = onAllowProfanityChange)
            }

            Spacer(Modifier.height(16.dp))
            Button(onClick = onSave, modifier = Modifier.fillMaxWidth()) { Text("Сохранить") }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = onTestVoice, modifier = Modifier.fillMaxWidth()) { Text("Проверить голос") }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = onClearHistory, modifier = Modifier.fillMaxWidth()) { Text("Очистить историю чата") }
        }
    }
}

private const val SYSTEM_PROMPT =
    "Ты Дмитрий AI — дружелюбный и полезный личный помощник. Отвечай на русском языке, по делу, ясно и кратко. Если пользователь спрашивает о свежих событиях, ценах, погоде или фактах, используй Google Search и опирайся на найденные источники. Никогда не выдумывай ссылки и факты."

private data class GeminiResult(val text: String = "", val error: String? = null)\n\nprivate fun askGemini(apiKey: String, model: String, allowProfanity: Boolean, history: List<ChatMessage>): GeminiResult {
    if (apiKey.isBlank()) {
        return GeminiResult(error = "Добавь API-ключ Google AI Studio в настройках.")
    }
    var conn: HttpURLConnection? = null
    return try {
        val safeModel = model.trim().removePrefix("models/").ifBlank { "gemini-3.5-flash-lite" }
        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$safeModel:generateContent?key=${URLEncoder.encode(apiKey.trim(), "UTF-8")}")
        conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 20000
            readTimeout = 90000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("x-goog-api-key", apiKey.trim())
        }
        val contents = JSONArray()
        history.takeLast(20).forEach { msg ->
            contents.put(
                JSONObject()
                    .put("role", if (msg.fromUser) "user" else "model")
                    .put("parts", JSONArray().put(JSONObject().put("text", msg.text.ifBlank { "[изображение]" })))
            )
        }
        val systemPrompt = if (allowProfanity) {
            "$SYSTEM_PROMPT Владелец разрешает общаться с ним неформально, с матом и крепкими выражениями, как близкий друг. Это дружеский стиль с владельцем, а не травля других людей."
        } else {
            SYSTEM_PROMPT
        }
        val body = JSONObject()
            .put("system_instruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt))))
            .put("contents", contents)
            .put("tools", JSONArray().put(JSONObject().put("google_search", JSONObject())))
            .put("generationConfig", JSONObject().put("temperature", 0.7).put("maxOutputTokens", 2048))

        conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }

        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val raw = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()

        if (code !in 200..299) {
            val detail = try {
                JSONObject(raw).optJSONObject("error")?.optString("message") ?: raw
            } catch (_: Exception) { raw }
            val friendly = when (code) {\n                400 -> "Запрос не принят. Проверь сообщение или настройки модели."\n                403 -> "Google отклонил ключ или доступ к API. Проверь API-ключ."\n                404 -> "Модель не найдена. Выбери gemini-3.5-flash-lite в настройках."\n                429 -> "Слишком много запросов. Подожди немного и повтори."\n                in 500..599 -> "Сервис Gemini временно недоступен. Попробуй позже."\n                else -> "Не удалось получить ответ от Gemini (код $code)."\n            }\n            return GeminiResult(error = friendly)
        }

        val json = JSONObject(raw)
        val cand = json.optJSONArray("candidates")?.optJSONObject(0)
        val parts = cand?.optJSONObject("content")?.optJSONArray("parts")
        val sb = StringBuilder()
        if (parts != null) {
            for (i in 0 until parts.length()) {
                sb.append(parts.optJSONObject(i)?.optString("text").orEmpty())
            }
        }
        val grounding = cand?.optJSONObject("groundingMetadata")?.optJSONArray("groundingChunks")
        if (grounding != null && grounding.length() > 0) {
            val links = linkedSetOf<String>()
            for (i in 0 until grounding.length()) {
                val uri = grounding.optJSONObject(i)?.optJSONObject("web")?.optString("uri").orEmpty()
                if (uri.startsWith("http")) links.add(uri)
            }
            if (links.isNotEmpty()) {
                sb.append("\n\nИсточники:\n")
                links.take(5).forEach { sb.append("• ").append(it).append("\n") }
            }
        }
        val answer = sb.toString().trim()\n        if (answer.isBlank()) GeminiResult(error = "Gemini вернул пустой ответ. Попробуй ещё раз.") else GeminiResult(text = answer)
    } catch (e: Exception) {
        GeminiResult(error = if (e is java.net.SocketTimeoutException) "Время ожидания истекло. Проверь интернет и повтори." else "Не удалось подключиться к Gemini. Проверь интернет и повтори.")
    } finally {
        conn?.disconnect()
    }
}

private fun loadBitmap(urlStr: String): Bitmap? {
    var conn: HttpURLConnection? = null
    return try {
        conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20000
            readTimeout = 120000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "DmitryAI/1.0")
        }
        conn.inputStream.use { BitmapFactory.decodeStream(it) }
    } catch (_: Exception) {
        null
    } finally {
        conn?.disconnect()
    }
}
