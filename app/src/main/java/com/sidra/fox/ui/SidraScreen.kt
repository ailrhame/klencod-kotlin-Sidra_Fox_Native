package com.sidra.fox.ui

import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sidra.fox.data.ChatMessage
import com.sidra.fox.data.UserSettings
import com.sidra.fox.ui.theme.SidraPalette
import com.sidra.fox.ui.theme.palettes
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private val themes = listOf(
    "night" to "ليلي", "day" to "نهاري", "midnight" to "منتصف الليل",
    "forest" to "الغابة", "sunset" to "الغروب", "ocean" to "المحيط",
    "mono" to "أحادي", "sakura" to "ساكورا", "cyberpunk" to "سايبربانك", "coffee" to "القهوة"
)

@Composable
fun SidraApp(vm: SidraViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    val basePalette = palettes[state.settings.theme] ?: palettes.getValue("night")
    val accentColor = when (state.settings.accent) {
        "violet" -> Color(0xFFB06BFF)
        "pink" -> Color(0xFFFF6BB0)
        "blue" -> Color(0xFF4D7CFF)
        "green" -> Color(0xFF3FB87A)
        "gold" -> Color(0xFFD4A574)
        "cyan" -> Color(0xFF22D3EE)
        else -> basePalette.primary
    }
    val p = basePalette.copy(primary = accentColor)
    var input by remember { mutableStateOf("") }
    var showSettings by remember { mutableStateOf(false) }
    var showSearch by remember { mutableStateOf(false) }
    var toast by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let {
            val name = context.contentResolver.query(it, null, null, null, null)?.use { c ->
                val index = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (c.moveToFirst() && index >= 0) c.getString(index) else "import.txt"
            } ?: "import.txt"
            vm.importUri(it, name)
        }
    }
    val backupPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let {
            runCatching { context.contentResolver.openInputStream(it)?.bufferedReader()?.use { r -> r.readText() } }
                .getOrNull()?.let(vm::importBackup)
        }
    }
    val speechPicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val spoken = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (!spoken.isNullOrBlank()) input = listOf(input, spoken).filter { it.isNotBlank() }.joinToString(" ")
        }
    }
    var tts by remember { mutableStateOf<TextToSpeech?>(null) }
    DisposableEffect(context) {
        val engine = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) tts?.language = Locale("ar")
        }
        tts = engine
        onDispose { engine.stop(); engine.shutdown(); tts = null }
    }

    LaunchedEffect(state.toast) {
        if (state.toast != null) {
            toast = state.toast
            kotlinx.coroutines.delay(2300)
            toast = null
            vm.clearToast()
        }
    }

    Surface(Modifier.fillMaxSize(), color = p.background) {
        Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                TopBar(p, onSearch = { showSearch = !showSearch }, onSettings = { showSettings = true })
                StatsStrip(p, state.stats.xp, state.stats.coins, state.stats.level)
                AnimatedVisibility(showSearch) {
                    Row(
                        Modifier.fillMaxWidth().background(p.panel).padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        BasicTextField(
                            value = state.searchQuery,
                            onValueChange = vm::setSearch,
                            modifier = Modifier.weight(1f).clip(RoundedCornerShape(20.dp))
                                .background(p.surface).padding(12.dp),
                            singleLine = true,
                            textStyle = androidx.compose.ui.text.TextStyle(color = p.text, fontSize = 14.sp),
                            decorationBox = { inner -> Box { if (state.searchQuery.isEmpty()) Text("ابحث في المحادثة...", color = p.muted); inner() } }
                        )
                        IconButton(onClick = { vm.setSearch(""); showSearch = false }) { Icon(Icons.Default.Close, null, tint = p.dim) }
                    }
                }
                if (state.messages.any { it.pinned }) {
                    Row(Modifier.fillMaxWidth().background(p.panel).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        state.messages.filter { it.pinned }.take(4).forEach {
                            Surface(color = p.surface, shape = RoundedCornerShape(14.dp), modifier = Modifier.weight(1f)) {
                                Text(it.text.take(22), Modifier.padding(7.dp), color = p.text, fontSize = 10.sp, maxLines = 1)
                            }
                        }
                    }
                }
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    ChatArea(
                        messages = state.messages.filter { state.searchQuery.isBlank() || it.text.contains(state.searchQuery, true) },
                        settings = state.settings,
                        palette = p,
                        onPin = vm::pin,
                        onLike = vm::like,
                        onDislike = vm::dislike,
                        onTranslate = vm::translateMessage,
                        onSpeak = { text -> tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "zenith-${text.hashCode()}") }
                    )
                    WeatherLayer(state.settings.weather, p, Modifier.fillMaxSize())
                    if (state.busy) {
                        Surface(Modifier.align(Alignment.BottomCenter).padding(12.dp), color = p.surface, shape = CircleShape) {
                            Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = p.primary)
                                Spacer(Modifier.width(8.dp)); Text("Sidra Fox تكتب...", color = p.dim, fontSize = 12.sp)
                            }
                        }
                    }
                }
                Composer(
                    input = input,
                    onInput = { input = it },
                    palette = p,
                    onSend = { vm.sendMessage(input); input = "" },
                    onEmoji = { input += " 😊" },
                    onMic = {
                        if (SpeechRecognizer.isRecognitionAvailable(context)) {
                            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ar-SA")
                                putExtra(RecognizerIntent.EXTRA_PROMPT, "تحدث الآن")
                            }
                            speechPicker.launch(intent)
                        } else toast = "خدمة التعرف الصوتي غير متاحة على هذا الجهاز"
                    }
                )
            }

            if (showSettings) {
                SettingsSheet(
                    settings = state.settings,
                    palette = p,
                    stats = state.stats,
                    onClose = { showSettings = false },
                    onTheme = vm::chooseTheme,
                    onFont = vm::setFont,
                    onFontSize = vm::setFontSize,
                    onBubble = vm::setBubble,
                    onWeather = vm::setWeather,
                    onAccent = vm::setAccent,
                    onMessageStyle = vm::setMessageStyle,
                    onReverse = vm::reverseMessages,
                    onClearChat = vm::clearChat,
                    onClearMemory = vm::clearKnowledge,
                    onImport = { filePicker.launch(arrayOf("text/plain", "application/pdf", "application/octet-stream")) },
                    onImportBackup = { backupPicker.launch(arrayOf("application/json", "text/plain")) },
                    onExportBackup = {
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "application/json"
                            putExtra(Intent.EXTRA_TEXT, vm.exportBackup())
                        }
                        context.startActivity(Intent.createChooser(send, "تصدير نسخة SIDRA"))
                    },
                    onGame = vm::startGame,
                )
            }
            if (toast != null) {
                Surface(
                    Modifier.align(Alignment.BottomCenter).padding(bottom = 88.dp, start = 20.dp, end = 20.dp)
                        .shadow(12.dp, RoundedCornerShape(24.dp)),
                    color = p.surface, shape = RoundedCornerShape(24.dp)
                ) {
                    Text(toast!!, Modifier.padding(horizontal = 18.dp, vertical = 12.dp), color = p.text, fontSize = 13.sp)
                }
            }
        }
    }
}

@Composable
private fun TopBar(p: SidraPalette, onSearch: () -> Unit, onSettings: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(56.dp).background(p.panel).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(36.dp).clip(RoundedCornerShape(12.dp)).background(Brush.linearGradient(listOf(p.secondary, p.primary))), contentAlignment = Alignment.Center) {
            Icon(Icons.Default.Star, null, tint = androidx.compose.ui.graphics.Color.White)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text("Sidra Fox", color = p.text, fontSize = 15.sp, fontWeight = FontWeight.ExtraBold)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(p.success))
                Spacer(Modifier.width(5.dp)); Text("متصل الآن", color = p.dim, fontSize = 11.sp)
            }
        }
        IconButton(onClick = onSearch) { Icon(Icons.Default.Search, null, tint = p.text) }
        IconButton(onClick = onSettings) { Icon(Icons.Default.MoreVert, null, tint = p.text) }
    }
}

@Composable
private fun StatsStrip(p: SidraPalette, xp: Int, coins: Int, level: Int) {
    Row(
        Modifier.fillMaxWidth().height(44.dp).background(p.panel).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        StatChip("★", "$xp XP", p.accent, p)
        StatChip("◈", "$coins", p.warning, p)
        StatChip("♛", "LEVEL $level", p.secondary, p)
    }
}

@Composable
private fun StatChip(icon: String, value: String, tint: androidx.compose.ui.graphics.Color, p: SidraPalette) {
    Row(Modifier.clip(RoundedCornerShape(14.dp)).background(p.surface.copy(alpha = .55f))
        .border(1.dp, p.text.copy(alpha = .07f), RoundedCornerShape(14.dp)).padding(horizontal = 12.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(icon, color = tint, fontSize = 13.sp); Spacer(Modifier.width(6.dp))
        Text(value, color = p.text, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun ChatArea(
    messages: List<ChatMessage>,
    settings: UserSettings,
    palette: SidraPalette,
    onPin: (ChatMessage) -> Unit,
    onLike: (ChatMessage) -> Unit,
    onDislike: (ChatMessage) -> Unit,
    onTranslate: (String) -> Unit,
    onSpeak: (String) -> Unit
) {
    LazyColumn(
        Modifier.fillMaxSize().background(palette.background).padding(horizontal = 14.dp, vertical = 12.dp),
        reverseLayout = false,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        items(messages, key = { it.id }) { message ->
            MessageBubble(message, settings, palette, onPin, onLike, onDislike, onTranslate, onSpeak)
        }
    }
}

@Composable
private fun MessageBubble(
    message: ChatMessage,
    settings: UserSettings,
    p: SidraPalette,
    onPin: (ChatMessage) -> Unit,
    onLike: (ChatMessage) -> Unit,
    onDislike: (ChatMessage) -> Unit,
    onTranslate: (String) -> Unit,
    onSpeak: (String) -> Unit
) {
    val user = message.sender == "user"
    val radius = if (settings.messageStyle == "minimal") 12 else settings.bubbleRadius
    val shape = RoundedCornerShape(
        topStart = radius.dp,
        topEnd = radius.dp,
        bottomStart = if (user) 6.dp else radius.dp,
        bottomEnd = if (user) radius.dp else 6.dp
    )
    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = if (user xor settings.reverseMessages) Alignment.End else Alignment.Start
    ) {
        Column(
            Modifier.fillMaxWidth(if (settings.messageStyle == "minimal") .92f else .85f)
                .then(if (settings.messageStyle == "outline") Modifier.border(1.dp, if (user) p.primary else p.muted, shape) else Modifier.shadow(3.dp, shape))
                .clip(shape)
                .then(
                    if (settings.messageStyle == "gradient" || settings.messageStyle == "classic") {
                        Modifier.background(
                            if (user) Brush.linearGradient(listOf(p.userBubbleStart, p.userBubbleEnd))
                            else Brush.linearGradient(listOf(p.botBubble, if (settings.messageStyle == "gradient") p.surface2 else p.botBubble)),
                            shape
                        )
                    } else {
                        Modifier.background(if (settings.messageStyle == "outline") p.surface.copy(alpha = .25f) else p.surface, shape)
                    }
                )
                .padding(horizontal = 14.dp, vertical = if (settings.messageStyle == "minimal") 7.dp else 10.dp)
        ) {
            Text(
                message.text,
                color = if (user && settings.messageStyle != "minimal" && settings.messageStyle != "outline") androidx.compose.ui.graphics.Color.White else p.text,
                fontSize = settings.fontSize.sp,
                lineHeight = (settings.fontSize * settings.lineHeight).sp,
                fontFamily = nativeFont(settings.font)
            )
            Spacer(Modifier.height(5.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(message.timestamp)), color = if (user && settings.messageStyle != "minimal" && settings.messageStyle != "outline") androidx.compose.ui.graphics.Color.White.copy(alpha = .7f) else p.muted, fontSize = 10.sp)
                Spacer(Modifier.weight(1f))
                IconButton(onClick = { onPin(message) }, modifier = Modifier.size(25.dp)) {
                    Icon(Icons.Default.PushPin, null, tint = if (message.pinned) p.primary else p.dim, modifier = Modifier.size(14.dp))
                }
            }
            if (!user) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TinyAction("👍", p, onClick = { onLike(message) }, active = message.feedback == 1)
                    TinyAction("👎", p, onClick = { onDislike(message) }, active = message.feedback == -1)
                    TinyAction("🌐", p, onClick = { onTranslate(message.text) })
                    TinyAction("🔊", p, onClick = { onSpeak(message.text) })
                }
            }
        }
    }
}

@Composable
private fun TinyAction(label: String, p: SidraPalette, onClick: () -> Unit, active: Boolean = false) {
    Surface(
        modifier = Modifier.size(30.dp).clickable(onClick = onClick),
        color = if (active) p.primary.copy(alpha = .2f) else p.surface.copy(alpha = .35f),
        shape = CircleShape
    ) {
        Box(contentAlignment = Alignment.Center) { Text(label, fontSize = 12.sp) }
    }
}

@Composable
private fun Composer(input: String, onInput: (String) -> Unit, palette: SidraPalette, onSend: () -> Unit, onEmoji: () -> Unit, onMic: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(palette.panel).padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            Modifier.weight(1f).clip(RoundedCornerShape(24.dp)).background(palette.surface)
                .border(1.dp, palette.text.copy(alpha = .07f), RoundedCornerShape(24.dp)).padding(horizontal = 8.dp, vertical = 5.dp),
            verticalAlignment = Alignment.Bottom
        ) {
            BasicTextField(
                value = input, onValueChange = onInput,
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 36.dp).padding(horizontal = 5.dp, vertical = 8.dp),
                textStyle = androidx.compose.ui.text.TextStyle(color = palette.text, fontSize = 15.sp, lineHeight = 21.sp),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { if (input.isNotBlank()) onSend() }),
                decorationBox = { inner ->
                    Box {
                        if (input.isEmpty()) Text("اكتب رسالتك...", color = palette.muted, fontSize = 14.sp)
                        inner()
                    }
                }
            )
            IconButton(onClick = onEmoji, modifier = Modifier.size(34.dp)) { Icon(Icons.Default.EmojiEmotions, null, tint = palette.dim, modifier = Modifier.size(18.dp)) }
            IconButton(onClick = onMic, modifier = Modifier.size(34.dp)) { Icon(Icons.Default.Mic, null, tint = palette.dim, modifier = Modifier.size(18.dp)) }
        }
        Box(
            Modifier.size(44.dp).clip(CircleShape)
                .background(Brush.linearGradient(listOf(palette.secondary, palette.primary)))
                .clickable(enabled = input.isNotBlank(), onClick = onSend),
            contentAlignment = Alignment.Center
        ) { Icon(Icons.Default.Send, null, tint = androidx.compose.ui.graphics.Color.White) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsSheet(
    settings: UserSettings, palette: SidraPalette, stats: com.sidra.fox.data.SidraStats,
    onClose: () -> Unit, onTheme: (String) -> Unit, onFont: (String) -> Unit,
    onFontSize: (Int) -> Unit, onBubble: (Int) -> Unit, onWeather: (String) -> Unit,
    onAccent: (String) -> Unit, onMessageStyle: (String) -> Unit, onReverse: () -> Unit, onClearChat: () -> Unit,
    onClearMemory: () -> Unit, onImport: () -> Unit, onImportBackup: () -> Unit,
    onExportBackup: () -> Unit, onGame: (String) -> Unit
) {
    ModalBottomSheet(onDismissRequest = onClose, containerColor = palette.surface, contentColor = palette.text) {
        LazyColumn(Modifier.fillMaxWidth().padding(horizontal = 18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Text("Sidra Fox · الإعدادات", color = palette.primary, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold)
                Text("المظهر والتخصيص والذاكرة والأدوات", color = palette.dim, fontSize = 12.sp)
            }
            item { SectionTitle("المظهر والثيمات", palette) }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    themes.chunked(2).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            row.forEach { (id, name) ->
                                val t = palettes.getValue(id)
                                Surface(
                                    Modifier.weight(1f).height(56.dp).clickable { onTheme(id) },
                                    color = t.background, shape = RoundedCornerShape(14.dp),
                                    border = if (settings.theme == id) androidx.compose.foundation.BorderStroke(2.dp, palette.primary) else null
                                ) {
                                    Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Box(Modifier.size(12.dp).clip(CircleShape).background(t.primary))
                                        Spacer(Modifier.width(8.dp)); Text(name, color = t.text, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            item { SectionTitle("الخط والحجم", palette) }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("cairo", "tajawal", "almarai", "amiri", "reemkufi", "plexar", "notokufi", "jetbrains").forEach { id ->
                        FilterChip(selected = settings.font == id, onClick = { onFont(id) }, label = { Text(id, fontSize = 10.sp) })
                    }
                }
            }
            item {
                Text("حجم النص: ${settings.fontSize}sp", color = palette.dim)
                Slider(value = settings.fontSize.toFloat(), onValueChange = { onFontSize(it.roundToInt()) }, valueRange = 12f..22f)
                Text("استدارة الفقاعات: ${settings.bubbleRadius}dp", color = palette.dim)
                Slider(value = settings.bubbleRadius.toFloat(), onValueChange = { onBubble(it.roundToInt()) }, valueRange = 8f..30f)
                Text("تباعد الأسطر: ${settings.lineHeight}", color = palette.dim)
            }
            item { SectionTitle("الألوان المميزة", palette) }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    listOf("default", "violet", "pink", "blue", "green", "gold", "cyan").forEach { id ->
                        val color = when (id) {
                            "pink" -> androidx.compose.ui.graphics.Color(0xFFFF6BB0)
                            "blue" -> androidx.compose.ui.graphics.Color(0xFF4D7CFF)
                            "green" -> androidx.compose.ui.graphics.Color(0xFF3FB87A)
                            "gold" -> androidx.compose.ui.graphics.Color(0xFFD4A574)
                            "cyan" -> androidx.compose.ui.graphics.Color(0xFF22D3EE)
                            "violet" -> androidx.compose.ui.graphics.Color(0xFFB06BFF)
                            else -> palette.primary
                        }
                        Box(Modifier.size(34.dp).clip(CircleShape).background(color).clickable { onAccent(id) }
                            .border(if (settings.accent == id) 3.dp else 0.dp, palette.text, CircleShape))
                    }
                }
            }
            item { SectionTitle("تنسيق الرسائل", palette) }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("classic" to "كلاسيكي", "minimal" to "بسيط", "outline" to "محدد", "gradient" to "متدرج").forEach { (id, label) ->
                        FilterChip(selected = settings.messageStyle == id, onClick = { onMessageStyle(id) }, label = { Text(label) })
                    }
                }
            }
            item { SectionTitle("الأجواء", palette) }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("none" to "عادي", "rain" to "مطر", "snow" to "ثلج", "stars" to "نجوم", "leaves" to "أوراق").forEach { (id, label) ->
                        FilterChip(selected = settings.weather == id, onClick = { onWeather(id) }, label = { Text(label) })
                    }
                }
            }
            item { SectionTitle("عام", palette) }
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("عكس جهة الرسائل", Modifier.weight(1f), color = palette.text)
                    Switch(settings.reverseMessages, onCheckedChange = { onReverse() })
                }
            }
            item { SectionTitle("الذاكرة والملفات", palette) }
            item {
                Text("أزواج الأسئلة والأجوبة: ${stats.knowledgeCount}", color = palette.dim)
                Button(onClick = onImport, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Default.UploadFile, null); Spacer(Modifier.width(6.dp)); Text("رفع ملف TXT / PDF") }
                OutlinedButton(onClick = onClearMemory, modifier = Modifier.fillMaxWidth()) { Text("مسح الذاكرة الحالية") }
            }
            item { SectionTitle("أدوات متقدمة", palette) }
            item {
                Button(onClick = onExportBackup, modifier = Modifier.fillMaxWidth()) { Text("تصدير نسخة احتياطية") }
                OutlinedButton(onClick = onImportBackup, modifier = Modifier.fillMaxWidth()) { Text("استيراد نسخة احتياطية") }
                OutlinedButton(onClick = onClearChat, modifier = Modifier.fillMaxWidth()) { Text("مسح المحادثة") }
            }
            item { SectionTitle("الألعاب", palette) }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(onClick = { onGame("quiz") }) { Text("لعبة الأسئلة") }
                    Button(onClick = { onGame("challenge") }) { Text("تحدي السرعة") }
                }
            }
            item {
                Text("الإحصائيات", color = palette.primary, fontWeight = FontWeight.Bold)
                Text("الأسئلة: ${stats.questions}  ·  الإعجابات: ${stats.likes}  ·  عدم الإعجاب: ${stats.dislikes}", color = palette.dim, fontSize = 12.sp)
                Spacer(Modifier.height(12.dp))
                Text("المطور: @N5CR4", color = palette.muted, fontSize = 11.sp)
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun nativeFont(id: String): FontFamily = when (id) {
    "amiri" -> FontFamily.Serif
    "jetbrains" -> FontFamily.Monospace
    "reemkufi", "notokufi" -> FontFamily.SansSerif
    "tajawal", "almarai", "plexar", "cairo" -> FontFamily.Default
    else -> FontFamily.Default
}

@Composable
private fun SectionTitle(title: String, p: SidraPalette) {
    Text(title, color = p.primary, fontSize = 15.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.padding(top = 10.dp))
}


@Composable
private fun WeatherLayer(weather: String, p: SidraPalette, modifier: Modifier = Modifier) {
    if (weather == "none") return
    Canvas(modifier) {
        val tint = when (weather) {
            "rain" -> Color(0x887AB6FF)
            "snow" -> Color(0x99FFFFFF)
            "stars" -> Color(0x99FFD86B)
            "leaves" -> Color(0x99D4A574)
            else -> p.primary.copy(alpha = .15f)
        }
        val count = if (weather == "rain") 70 else 34
        repeat(count) { i ->
            val x = (i * 73f % size.width)
            val y = (i * 137f % size.height)
            when (weather) {
                "rain" -> drawLine(tint, Offset(x, y), Offset(x - 5.dp.toPx(), y + 15.dp.toPx()), 1.dp.toPx(), cap = StrokeCap.Round)
                "snow" -> drawCircle(tint, if (i % 3 == 0) 2.2.dp.toPx() else 1.3.dp.toPx(), Offset(x, y))
                "stars" -> drawCircle(tint, 1.5.dp.toPx(), Offset(x, y))
                "leaves" -> drawOval(tint, Offset(x, y), androidx.compose.ui.geometry.Size(4.dp.toPx(), 8.dp.toPx()))
            }
        }
    }
}

