package ru.dmitryai.app

import android.content.Context
import android.Manifest
import android.content.pm.PackageManager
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale
import android.util.Base64
import android.util.Log
import java.io.ByteArrayOutputStream
import java.util.Calendar

private val AppBackground = Color(0xFF0B1220)
private val Panel = Color(0xFF111C2E)
private val Field = Color(0xFF1E293B)
private val Border = Color(0xFF475569)
private val MainText = Color(0xFFEAF0FF)
private const val DEFAULT_MODEL = "gemini-3.5-flash-lite"
private const val IMAGE_MODEL = "gemini-2.5-flash-image"
private const val DAILY_IMAGE_LIMIT = 75

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    background = AppBackground,
                    surface = Panel,
                    primary = Color(0xFF3B82F6),
                    onBackground = MainText,
                    onSurface = MainText
                ),
                typography = Typography(
                    bodyLarge = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Default, fontSize = 14.sp),
                    bodyMedium = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Default, fontSize = 14.sp),
                    bodySmall = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Default, fontSize = 12.sp),
                    titleLarge = MaterialTheme.typography.titleLarge.copy(fontFamily = FontFamily.Default, fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
                    titleMedium = MaterialTheme.typography.titleMedium.copy(fontFamily = FontFamily.Default, fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
                    labelLarge = MaterialTheme.typography.labelLarge.copy(fontFamily = FontFamily.Default, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                )
            ) { App() }
        }
    }
}

data class ChatMessage(val fromUser: Boolean, val text: String, val image: Bitmap? = null, val thoughts: String = "")
data class GeminiResult(val text: String = "", val error: String? = null, val thoughts: String = "", val grounding: String = "")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun App() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("dmitry", Context.MODE_PRIVATE) }
    var apiKey by remember { mutableStateOf(prefs.getString("gemini_key", "") ?: "") }
    var model by remember { mutableStateOf(DEFAULT_MODEL) }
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
    var selectedPhoto by remember { mutableStateOf<Bitmap?>(null) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val ttsRef = remember { mutableStateOf<TextToSpeech?>(null) }

    var callController by remember { mutableStateOf<VoiceCallController?>(null) }
    var callActive by remember { mutableStateOf(false) }
    var callStatus by remember { mutableStateOf("Подготовка…") }
    var callError by remember { mutableStateOf<String?>(null) }

    fun startCallController() {
        if (apiKey.isBlank()) {
            apiError = "Добавь API-ключ Google AI Studio в настройках."
            return
        }
        callError = null
        callActive = true
        val controller = VoiceCallController(
            context = context,
            apiKey = { apiKey },
            model = { model },
            allowProfanity = { allowProfanity },
            onStatus = { callStatus = it },
            onError = { callError = it; apiError = it },
            onUserText = { messages.add(ChatMessage(true, it)) },
            onAssistantText = { messages.add(ChatMessage(false, it)) },
            onFinished = {
                callActive = false
                callController = null
            }
        )
        callController = controller
        controller.start()
    }

    val microphonePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startCallController()
        else callError = "Для звонка необходимо разрешение на микрофон."
    }

    DisposableEffect(Unit) {
        var engine: TextToSpeech? = null
        engine = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val languageResult = engine?.setLanguage(Locale("ru", "RU"))
                if (languageResult == TextToSpeech.LANG_MISSING_DATA || languageResult == TextToSpeech.LANG_NOT_SUPPORTED) {
                    engine?.language = Locale.getDefault()
                }
                engine?.setSpeechRate(1.0f)
                ttsRef.value = engine
            }
        }
        onDispose {
            engine?.stop()
            engine?.shutdown()
        }
    }

    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) try { context.contentResolver.openInputStream(uri)?.use { selectedPhoto = BitmapFactory.decodeStream(it) } } catch (e: Exception) { apiError = "Не удалось открыть фото: ${e.message}" }
    }

    val speechLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { input = it }
    }

    LaunchedEffect(Unit) {
        if (messages.isEmpty()) {
            messages.add(
                ChatMessage(
                    false,
                    if (apiKey.isBlank())
                        "Привет! Я Дмитрий AI. Открой настройки (шестерёнка) и добавь API-ключ Google AI Studio. Получить его можно на aistudio.google.com/apikey."
                    else
                        "Привет! Я Дмитрий AI. Спроси что угодно — помогу разобраться и просто поболтать."
                )
            )
        }
    }

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.lastIndex)
    }

    fun send(text: String, addUserMessage: Boolean = true) {
        val prompt = text.trim()
        if (prompt.isEmpty() || sending) return
        if (apiKey.isBlank()) {
            apiError = "Добавь API-ключ Google AI Studio в настройках."
            lastFailedPrompt = prompt
            return
        }
        if (addUserMessage) messages.add(ChatMessage(true, prompt))
        input = ""
        apiError = null
        lastFailedPrompt = prompt
        sending = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                askGemini(apiKey.trim(), model, allowProfanity, messages.toList())
            }
            sending = false
            if (result.error != null) {
                apiError = result.error
            } else {
                messages.add(ChatMessage(false, result.text + if (result.grounding.isNotBlank()) "\n\nИсточники поиска:\n${result.grounding}" else "", thoughts = result.thoughts))
                lastFailedPrompt = null
                if (ttsEnabled) ttsRef.value?.speak(result.text, TextToSpeech.QUEUE_FLUSH, null, "dmitry")
            }
        }
    }

    fun generateImage(prompt: String) {
        val cleanPrompt = prompt.trim()
        if (cleanPrompt.isEmpty() || sending) return
        messages.add(ChatMessage(true, "Нарисуй: $cleanPrompt"))
        sending = true
        scope.launch {
            val today = Calendar.getInstance().get(Calendar.DAY_OF_YEAR)
            val savedDay = prefs.getInt("image_day", -1)
            var used = if (savedDay == today) prefs.getInt("image_count", 0) else 0
            if (used >= DAILY_IMAGE_LIMIT) {
                messages.add(ChatMessage(false, "Достигнут бесплатный дневной лимит ($DAILY_IMAGE_LIMIT изображений)."))
                sending = false
                return@launch
            }
            val generated = withContext(Dispatchers.IO) { generateGeminiImage(apiKey, cleanPrompt, selectedPhoto) }
            val bitmap = generated.bitmap ?: withContext(Dispatchers.IO) {
                val url = "https://image.pollinations.ai/prompt/" + URLEncoder.encode(generated.fallbackPrompt, "UTF-8") +
                    "?width=1024&height=1024&nologo=true&seed=" + System.currentTimeMillis()
                loadBitmap(url)
            }
            if (bitmap != null) {
                used++
                prefs.edit().putInt("image_day", today).putInt("image_count", used).apply()
                messages.add(ChatMessage(false, (if (generated.usedFallback) "Использован бесплатный резервный генератор.\n" else "") + (generated.notice ?: ""), bitmap))
            } else messages.add(ChatMessage(false, generated.notice ?: "Генератор изображения не вернул картинку."))
            selectedPhoto = null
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
                    .putString("gemini_key", apiKey.trim())
                    .putString("gemini_model", model.trim().removePrefix("models/").ifBlank { DEFAULT_MODEL })
                    .putBoolean("tts_enabled", ttsEnabled)
                    .putBoolean("allow_profanity", allowProfanity)
                    .apply()
                model = model.trim().removePrefix("models/").ifBlank { DEFAULT_MODEL }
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
        modifier = Modifier.fillMaxSize(),
        containerColor = AppBackground,
        contentWindowInsets = WindowInsets(0),
        topBar = {
            TopAppBar(
                modifier = Modifier.heightIn(min = 52.dp),
                title = {
                    Row(
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                            .background(Field).padding(horizontal = 8.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Image(
                            painter = painterResource(R.drawable.profile_photo),
                            contentDescription = null,
                            modifier = Modifier.size(34.dp).clip(CircleShape),
                            contentScale = ContentScale.Crop
                        )
                        Spacer(Modifier.width(8.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                            Text("Дмитрий AI", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                            Text(
                                if (apiKey.isBlank()) "Ключ не задан" else "Онлайн • GEMINI",
                                fontSize = 11.sp,
                                color = Color(0xFF9FB2D0)
                            )
                        }
                    }
                },
                actions = {
                    IconButton(onClick = { showSettings = true }, modifier = Modifier.size(44.dp)) {
                        Icon(Icons.Filled.Settings, contentDescription = "Настройки", tint = Color.White)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = AppBackground, titleContentColor = Color.White)
            )
        },
        bottomBar = {
            Surface(
                color = Panel,
                tonalElevation = 4.dp,
                modifier = Modifier.fillMaxWidth().navigationBarsPadding().imePadding()
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth()
                        .padding(start = 6.dp, end = 6.dp, top = 6.dp, bottom = 6.dp)
                ) {
                    apiError?.let { error ->
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 3.dp)
                                .clip(RoundedCornerShape(10.dp)).background(Color(0xFF54252A))
                                .padding(start = 10.dp, end = 3.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(error, color = Color(0xFFFFD9D9), fontSize = 12.sp, lineHeight = 16.sp, modifier = Modifier.weight(1f))
                            TextButton(
                                onClick = { lastFailedPrompt?.let { send(it, addUserMessage = false) } },
                                enabled = !sending,
                                contentPadding = PaddingValues(horizontal = 7.dp, vertical = 2.dp)
                            ) { Text("Повторить", color = Color.White, fontSize = 12.sp) }
                            IconButton(onClick = { apiError = null }, modifier = Modifier.size(36.dp)) {
                                Text("×", color = Color.White, fontSize = 20.sp)
                            }
                        }
                    }
                    if (sending) {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth().height(2.dp),
                            color = Color(0xFF3B82F6),
                            trackColor = Field
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        IconButton(onClick = { showImageDialog = true }, enabled = !sending, modifier = Modifier.size(40.dp)) {
                            Icon(Icons.Filled.Photo, contentDescription = "Прикрепить изображение", tint = Color(0xFFCBD5E1))
                        }

                        IconButton(
                            onClick = {
                                if (android.os.Build.VERSION.SDK_INT >= 23 &&
                                    context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
                                ) {
                                    microphonePermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                } else {
                                    startCallController()
                                }
                            },
                            enabled = !sending && !callActive,
                            modifier = Modifier.size(40.dp)
                        ) {
                            Icon(Icons.Filled.Call, contentDescription = "Позвонить", tint = Color(0xFF22C55E))
                        }
                        IconButton(
                            onClick = {
                                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
                                    putExtra(RecognizerIntent.EXTRA_PROMPT, "Скажи запрос…")
                                }
                                try { speechLauncher.launch(intent) } catch (_: Exception) { apiError = "Голосовой ввод недоступен на этом устройстве." }
                            },
                            enabled = !sending,
                            modifier = Modifier.size(40.dp)
                        ) {
                            Icon(Icons.Filled.Mic, contentDescription = "Голосовой ввод", tint = Color(0xFFCBD5E1))
                        }
                        OutlinedTextField(
                            value = input,
                            onValueChange = { input = it },
                            modifier = Modifier.weight(1f),
                            placeholder = { Text("Сообщение…", color = Color(0xFFCBD5E1), fontSize = 14.sp) },
                            textStyle = androidx.compose.ui.text.TextStyle(
                                color = Color.White, fontSize = 14.sp, fontFamily = FontFamily.Default
                            ),
                            maxLines = 3,
                            shape = RoundedCornerShape(14.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = Color(0xFF3B82F6),
                                unfocusedBorderColor = Border,
                                focusedContainerColor = Field,
                                unfocusedContainerColor = Field,
                                focusedTextColor = Color.White,
                                unfocusedTextColor = Color.White,
                                cursorColor = Color(0xFF60A5FA)
                            )
                        )
                        IconButton(
                            onClick = { send(input) },
                            enabled = !sending && input.isNotBlank(),
                            modifier = Modifier.size(40.dp)
                        ) {
                            Icon(
                                Icons.Filled.Send,
                                contentDescription = "Отправить",
                                tint = if (input.isNotBlank() && !sending) Color(0xFF3B82F6) else Color(0xFFCBD5E1)
                            )
                        }
                    }
                }
            }
        }
    ) { _ ->
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().imePadding(),
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            items(messages) { message -> MessageBubble(message) }
        }
    }


    if (callActive) {
        Dialog(onDismissRequest = { }) {
            Surface(color = Panel, shape = RoundedCornerShape(22.dp), tonalElevation = 8.dp) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(22.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Text("Дмитрий AI", color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                    Text(callStatus, color = Color(0xFF93C5FD), fontSize = 15.sp)
                    callError?.let { Text(it, color = Color(0xFFFFB4AB), fontSize = 13.sp) }
                    Button(
                        onClick = { callController?.stop() },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB91C1C))
                    ) {
                        Icon(Icons.Filled.CallEnd, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Завершить")
                    }
                }
            }
        }
    }

    if (showImageDialog) {
        AlertDialog(
            onDismissRequest = { showImageDialog = false },
            title = { Text(if (selectedPhoto == null) "Что нарисовать?" else "Изменить фото", fontSize = 16.sp) },
            text = {
                OutlinedTextField(
                    value = imagePrompt,
                    onValueChange = { imagePrompt = it },
                    placeholder = { Text("Опиши картинку или изменения фона…") },
                    textStyle = androidx.compose.ui.text.TextStyle(fontSize = 14.sp, fontFamily = FontFamily.Default)
                )
            },
            confirmButton = {
                TextButton(onClick = { photoPicker.launch("image/*") }) { Text("Выбрать фото") }
                TextButton(onClick = {
                    val prompt = imagePrompt
                    showImageDialog = false
                    imagePrompt = ""
                    generateImage(prompt)
                }) { Text("Нарисовать") }
            },
            dismissButton = { TextButton(onClick = { showImageDialog = false }) { Text("Отмена") } },
            containerColor = Panel,
            titleContentColor = Color.White,
            textContentColor = MainText
        )
    }
}

@Composable
fun MessageBubble(msg: ChatMessage) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (msg.fromUser) Arrangement.End else Arrangement.Start
    ) {
        Column(
            modifier = Modifier.widthIn(max = 310.dp, min = 0.dp)
                .fillMaxWidth(0.85f)
                .clip(RoundedCornerShape(15.dp))
                .background(if (msg.fromUser) Color(0xFF1E5BB8) else Color(0xFF1A2438))
                .padding(horizontal = 10.dp, vertical = 8.dp)
        ) {
            if (msg.text.isNotBlank()) {
                Text(
                    msg.text,
                    color = MainText,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    fontFamily = FontFamily.Default,
                    fontWeight = FontWeight.Normal
                )
            }
            if (msg.thoughts.isNotBlank()) {
                var expanded by remember(msg.thoughts) { mutableStateOf(false) }
                TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Скрыть размышления" else "Размышления") }
                if (expanded) Text(msg.thoughts, color = Color(0xFFB7C5DC), fontSize = 12.sp, lineHeight = 17.sp)
            }
            msg.image?.let { bitmap ->
                Spacer(Modifier.height(6.dp))
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = "Сгенерированное изображение",
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)),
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
        modifier = Modifier.fillMaxSize().navigationBarsPadding(),
        topBar = {
            TopAppBar(
                title = { Text("Настройки", fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.size(44.dp)) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "Назад", tint = Color.White)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = AppBackground,
                    titleContentColor = Color.White,
                    navigationIconContentColor = Color.White
                )
            )
        },
        containerColor = AppBackground
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).imePadding()
                .padding(horizontal = 14.dp, vertical = 10.dp)
        ) {
            Text("Ключ Google AI Studio", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            Spacer(Modifier.height(5.dp))
            OutlinedTextField(
                value = apiKey,
                onValueChange = onApiKeyChange,
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("AIza…") },
                singleLine = true,
                textStyle = androidx.compose.ui.text.TextStyle(fontSize = 14.sp, fontFamily = FontFamily.Default),
                visualTransformation = PasswordVisualTransformation(),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    focusedBorderColor = Color(0xFF3B82F6),
                    unfocusedBorderColor = Border,
                    focusedContainerColor = Field,
                    unfocusedContainerColor = Field
                )
            )
            Spacer(Modifier.height(4.dp))
            Text("Ключ можно создать на aistudio.google.com/apikey", color = Color(0xFF9FB2D0), fontSize = 12.sp)
            Spacer(Modifier.height(12.dp))
            Text("Модель Gemini", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            Spacer(Modifier.height(5.dp))
            OutlinedTextField(
                value = model,
                onValueChange = onModelChange,
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                textStyle = androidx.compose.ui.text.TextStyle(fontSize = 14.sp, fontFamily = FontFamily.Default),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    focusedBorderColor = Color(0xFF3B82F6),
                    unfocusedBorderColor = Border,
                    focusedContainerColor = Field,
                    unfocusedContainerColor = Field
                )
            )
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Озвучивать ответы", color = Color.White, fontSize = 14.sp, modifier = Modifier.weight(1f))
                Switch(checked = ttsEnabled, onCheckedChange = onTtsChange)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Разрешить мат", color = Color.White, fontSize = 14.sp, modifier = Modifier.weight(1f))
                Switch(checked = allowProfanity, onCheckedChange = onAllowProfanityChange)
            }
            Spacer(Modifier.height(10.dp))
            Button(onClick = onSave, modifier = Modifier.fillMaxWidth().height(44.dp)) { Text("Сохранить") }
            Spacer(Modifier.height(7.dp))
            OutlinedButton(onClick = onTestVoice, modifier = Modifier.fillMaxWidth().height(42.dp)) { Text("Проверить голос") }
            Spacer(Modifier.height(7.dp))
            OutlinedButton(onClick = onClearHistory, modifier = Modifier.fillMaxWidth().height(42.dp)) { Text("Очистить историю чата") }
        }
    }
}

private const val SYSTEM_PROMPT =
    "Ты Дмитрий AI — дружелюбный и полезный личный помощник. Отвечай на русском языке, по делу, ясно и кратко. Если пользователь спрашивает о свежих событиях, ценах, погоде или фактах, используй Google Search и опирайся на найденные источники. Не выдумывай ссылки и факты."

fun askGemini(apiKey: String, model: String, allowProfanity: Boolean, history: List<ChatMessage>): GeminiResult {
    if (apiKey.isBlank()) return GeminiResult(error = "Добавь API-ключ Google AI Studio в настройках.")
    var connection: HttpURLConnection? = null
    return try {
        val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash-lite:generateContent?key=" + URLEncoder.encode(apiKey.trim(), "UTF-8")
        connection = (URL(endpoint).openConnection() as HttpURLConnection).apply { requestMethod = "POST"; connectTimeout = 15000; readTimeout = 60000; doInput = true; doOutput = true; useCaches = false; setRequestProperty("Content-Type", "application/json; charset=UTF-8"); setRequestProperty("Accept", "application/json") }
        val contents = JSONArray()
        history.takeLast(30).forEach { m -> if (m.text.isNotBlank()) contents.put(JSONObject().put("role", if (m.fromUser) "user" else "model").put("parts", JSONArray().put(JSONObject().put("text", m.text)))) }
        val systemText = SYSTEM_PROMPT + if (allowProfanity) " Владелец разрешает дружеский неформальный стиль и мат." else ""
        val body = JSONObject().put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemText)))).put("contents", contents).put("tools", JSONArray().put(JSONObject().put("google_search", JSONObject()))).put("generationConfig", JSONObject().put("maxOutputTokens", 4096).put("thinkingConfig", JSONObject().put("includeThoughts", true).put("thinkingLevel", "MEDIUM")))
        val bytes = body.toString().toByteArray(Charsets.UTF_8); connection.setFixedLengthStreamingMode(bytes.size); connection.outputStream.use { it.write(bytes) }
        val status = connection.responseCode
        val response = (if (status in 200..299) connection.inputStream else connection.errorStream)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
        if (status !in 200..299) { Log.e("DmitryAI", "Gemini HTTP $status: $response"); val msg = try { JSONObject(response).optJSONObject("error")?.optString("message").orEmpty() } catch (_: Exception) { response }; return GeminiResult(error = "Gemini HTTP $status: ${msg.take(900)}") }
        val json = JSONObject(response); val candidate = json.optJSONArray("candidates")?.optJSONObject(0); val parts = candidate?.optJSONObject("content")?.optJSONArray("parts")
        val answer = StringBuilder(); val thoughts = StringBuilder()
        if (parts != null) for (i in 0 until parts.length()) { val p = parts.optJSONObject(i) ?: continue; val t = p.optString("text"); if (t.isNotBlank()) if (p.optBoolean("thought", false)) thoughts.append(t).append("\n") else answer.append(t) }
        val grounding = StringBuilder(); val chunks = candidate?.optJSONObject("groundingMetadata")?.optJSONArray("groundingChunks")
        if (chunks != null) for (i in 0 until chunks.length()) { val web = chunks.optJSONObject(i)?.optJSONObject("web") ?: continue; val uri = web.optString("uri"); if (uri.isNotBlank()) grounding.append("• ").append(web.optString("title").ifBlank { uri }).append(": ").append(uri).append("\n") }
        GeminiResult(answer.toString().trim().ifBlank { "Ответ не содержит текстовой части." }, thoughts = thoughts.toString().trim(), grounding = grounding.toString().trim())
    } catch (e: Exception) { Log.e("DmitryAI", "Gemini request failed", e); GeminiResult(error = "Ошибка Gemini: ${e.javaClass.simpleName}: ${e.message ?: "без текста"}") } finally { connection?.disconnect() }
}

private data class ImageGenerationResult(val bitmap: Bitmap? = null, val usedFallback: Boolean = false, val fallbackPrompt: String = "", val notice: String? = null)

private fun generateGeminiImage(apiKey: String, prompt: String, photo: Bitmap?): ImageGenerationResult {
    val fallback = if (photo != null) "Photorealistic edited portrait based on the uploaded photo: $prompt. Preserve the person's general appearance and requested scene." else prompt
    if (apiKey.isBlank()) return ImageGenerationResult(usedFallback = true, fallbackPrompt = fallback, notice = "Gemini недоступен без API-ключа.")
    var connection: HttpURLConnection? = null
    return try {
        val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash-image:generateContent?key=" + URLEncoder.encode(apiKey.trim(), "UTF-8")
        connection = (URL(endpoint).openConnection() as HttpURLConnection).apply { requestMethod = "POST"; connectTimeout = 15000; readTimeout = 90000; doInput = true; doOutput = true; setRequestProperty("Content-Type", "application/json; charset=UTF-8") }
        val parts = JSONArray().put(JSONObject().put("text", prompt))
        if (photo != null) { val out = ByteArrayOutputStream(); photo.compress(Bitmap.CompressFormat.JPEG, 88, out); parts.put(JSONObject().put("inline_data", JSONObject().put("mime_type", "image/jpeg").put("data", Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)))) }
        val body = JSONObject().put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts))).put("generationConfig", JSONObject().put("responseModalities", JSONArray().put("TEXT").put("IMAGE")))
        val bytes = body.toString().toByteArray(Charsets.UTF_8); connection.setFixedLengthStreamingMode(bytes.size); connection.outputStream.use { it.write(bytes) }
        val status = connection.responseCode; val response = (if (status in 200..299) connection.inputStream else connection.errorStream)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
        if (status !in 200..299) { Log.e("DmitryAI", "Image Gemini HTTP $status: $response"); return ImageGenerationResult(usedFallback = true, fallbackPrompt = fallback, notice = "Gemini image HTTP $status; использован резервный генератор.") }
        val responseParts = JSONObject(response).optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
        if (responseParts != null) for (i in 0 until responseParts.length()) { val p = responseParts.optJSONObject(i); val inline = p?.optJSONObject("inlineData") ?: p?.optJSONObject("inline_data"); val encoded = inline?.optString("data").orEmpty(); if (encoded.isNotBlank()) { val data = Base64.decode(encoded, Base64.DEFAULT); return ImageGenerationResult(bitmap = BitmapFactory.decodeByteArray(data, 0, data.size)) } }
        ImageGenerationResult(usedFallback = true, fallbackPrompt = fallback, notice = "Gemini не вернул изображение; использован резервный генератор.")
    } catch (e: Exception) { Log.e("DmitryAI", "Image generation failed", e); ImageGenerationResult(usedFallback = true, fallbackPrompt = fallback, notice = "Ошибка Gemini image: ${e.message}; использован резервный генератор.") } finally { connection?.disconnect() }
}
private fun loadBitmap(urlString: String): Bitmap? {
    var connection: HttpURLConnection? = null
    return try {
        connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 60_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "DmitryAI/1.0")
        }
        if (connection.responseCode !in 200..299) return null
        connection.inputStream.use { BitmapFactory.decodeStream(it) }
    } catch (_: Exception) {
        null
    } finally {
        connection?.disconnect()
    }
}
