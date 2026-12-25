package com.eslam.nobodyai

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.io.File
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import java.util.Locale

private val NeonGreen = Color(0xFF39FF14)
private val NeonCyan = Color(0xFF00E5FF)
private val Bg = Color(0xFF000000)
private val CardBg = Color(0xFF06110D)

class MainActivity : ComponentActivity(), AssistantUi {

    private var status by mutableStateOf("جاهز. دوس على المايك وقول أمرك.")
    private var transcript by mutableStateOf("")
    private var reply by mutableStateOf("أهلًا بيك يا بشمهندس إسلام، أنا NOBODY AI.")
    private var listening by mutableStateOf(false)
    private var level by mutableFloatStateOf(0f)
    private var typed by mutableStateOf("")
    private var pendingTitle by mutableStateOf<String?>(null)
    private var pendingText by mutableStateOf("")
    private var pendingAction: (() -> Unit)? = null
    private var updateInfo by mutableStateOf<UpdateInfo?>(null)
    private var updateMsg by mutableStateOf("")
    private var downloadPct by mutableIntStateOf(-1)
    private var continuous by mutableStateOf(false)
    private var speakNotifs by mutableStateOf(false)
    private var bubbleOn by mutableStateOf(false)
    private var refreshTick by mutableIntStateOf(0)

    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        continuous = Prefs.continuous(this)
        speakNotifs = Prefs.speakNotifs(this)
        tts = TextToSpeech(this) { st ->
            if (st == TextToSpeech.SUCCESS) {
                val r = tts?.setLanguage(Locale("ar", "EG"))
                ttsReady = r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED
                if (!ttsReady) {
                    val r2 = tts?.setLanguage(Locale("ar"))
                    ttsReady = r2 != TextToSpeech.LANG_MISSING_DATA && r2 != TextToSpeech.LANG_NOT_SUPPORTED
                }
            }
        }
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = NeonGreen, secondary = NeonCyan,
                    background = Bg, surface = CardBg, onBackground = Color.White, onSurface = Color.White
                )
            ) { NobodyScreen() }
        }
        handleIntent(intent)
        checkUpdate(silent = true)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        val pTitle = intent.getStringExtra("pending_title")
        if (pTitle != null && PendingConfirmHolder.action != null) {
            pendingTitle = pTitle
            pendingText = intent.getStringExtra("pending_text") ?: ""
            pendingAction = PendingConfirmHolder.action
            PendingConfirmHolder.action = null
        }
        if (intent.getBooleanExtra("listen", false)) {
            handler.postDelayed({ startListening() }, 400)
        }
    }

    override fun onResume() { super.onResume(); refreshTick++ }
    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        recognizer?.destroy(); recognizer = null
        tts?.stop(); tts?.shutdown(); tts = null
        super.onDestroy()
    }

    override fun stopSpeaking() { tts?.stop() }

    override fun say(text: String) {
        reply = text
        status = "جاهز."
        if (ttsReady) tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "reply")
    }

    override fun confirm(title: String, text: String, action: () -> Unit) {
        pendingTitle = title; pendingText = text; pendingAction = action
        reply = text
        if (ttsReady) tts?.speak("$title. $text", TextToSpeech.QUEUE_FLUSH, null, "confirm")
    }

    fun runCommand(text: String) {
        transcript = text
        status = "بنفذ: $text"
        try {
            CommandEngine.execute(this, text, this)
        } catch (e: Exception) {
            // ممنوع الصمت: أي عطل في التنفيذ يظهر للمستخدم بدل ما الأمر يعدّي وخلاص
            say("سمعت «$text» بس حصل عطل وأنا بنفذ: ${e.message ?: "خطأ غير معروف"}. جرب تاني أو اكتب الأمر في الخانة.")
        }
    }

    // آخر كلام اتسمع جزئيًا في جلسة الاستماع الحالية، وعلامة إن الجلسة اتنفذت
    // عشان الأمر ميتنفذش مرتين ولا يضيع لو النتيجة النهائية مجتش.
    private var lastPartial = ""
    private var sessionExecuted = false
    private var sessionId = 0

    /** تنفيذ الكلام المسموع مرة واحدة بس في الجلسة، سواء جاي من نتيجة نهائية أو جزئية. */
    private fun executeHeard(text: String) {
        if (sessionExecuted || text.isBlank()) return
        sessionExecuted = true
        listening = false; level = 0f
        runCommand(text)
    }

    private var listenRetries = 0

    fun startListening() {
        listenRetries = 0
        beginListening()
    }

    private fun beginListening() {
        if (listening) return
        sessionId++
        sessionExecuted = false
        lastPartial = ""
        if (continuous) {
            // وقف خدمة الخلفية مؤقتًا عشان المايك ميبقاش مستخدم مرتين
            stopService(Intent(this, ContinuousVoiceService::class.java))
            continuous = false; Prefs.setContinuous(this, false)
        }
        // وقّف صوتي وامسح الأمر القديم، عشان المايك ميلقطش ردي ويفضل معروض
        tts?.stop()
        transcript = ""
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            say("محتاج إذن المايك الأول. دوس زرار «الأذونات الأساسية» ووافق.")
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            say("خدمة التعرف على الصوت مش متاحة على التليفون ده. اكتب الأمر في الخانة تحت.")
            return
        }
        // نفس الـrecognizer يتعاد استخدامه؛ التدمير وإعادة الإنشاء كل مرة
        // بيعلّق على ColorOS ويرجع ERROR_RECOGNIZER_BUSY
        if (recognizer == null) {
            recognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) { listening = true; status = "بسمعك… قول أمرك." }
                    override fun onBeginningOfSpeech() { status = "بسمعك…" }
                    override fun onRmsChanged(rmsdB: Float) { level = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f) }
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {
                        status = "بفهم الأمر…"
                        // حارس: على ColorOS ممكن الكلام يظهر جزئيًا وبعدين لا نتيجة
                        // نهائية ولا خطأ يوصل، فيعدّي الأمر من غير تنفيذ. لو عدى
                        // وقت ومفيش نتيجة، نفّذ آخر كلام مسموع بدل ما يضيع.
                        val sid = sessionId
                        handler.postDelayed({
                            if (sid == sessionId && !sessionExecuted && listening) {
                                if (lastPartial.isNotBlank()) executeHeard(lastPartial)
                                else {
                                    listening = false; level = 0f
                                    status = "ماسمعتش أمر واضح، دوس المايك وقول تاني."
                                }
                            }
                        }, 2500)
                    }
                    override fun onError(error: Int) {
                        if (sessionExecuted) return
                        // السبب الرئيسي لضياع الأوامر: التعرف بيرجع كلام جزئي
                        // معروض على الشاشة وبعدين ERROR_NO_MATCH بدل نتيجة نهائية.
                        // الكلام المسموع لازم يتنفذ أو ياخد رد واضح، مش يترمي.
                        if (lastPartial.isNotBlank()) { executeHeard(lastPartial); return }
                        listening = false; level = 0f
                        if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ||
                            error == SpeechRecognizer.ERROR_CLIENT) {
                            // الـrecognizer علّق: دمّره عشان المحاولة الجاية تعمل واحد جديد
                            recognizer?.destroy(); recognizer = null
                        }
                        val retryable = error == SpeechRecognizer.ERROR_NO_MATCH ||
                            error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ||
                            error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ||
                            error == SpeechRecognizer.ERROR_CLIENT
                        if (retryable && listenRetries < 1) {
                            listenRetries++
                            status = "ماسمعتش كويس، قول تاني… بسمعك."
                            handler.postDelayed({ if (!listening) beginListening() }, 600)
                            return
                        }
                        transcript = ""
                        status = when (error) {
                            SpeechRecognizer.ERROR_NO_MATCH -> "مافهمتش، دوس المايك وقول تاني."
                            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "ماسمعتش حاجة، دوس المايك وقول."
                            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "إذن المايك مش مفعّل."
                            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                                "التعرف على الصوت محتاج نت على الجهاز ده (خدمة جوجل). الأوامر نفسها بتتنفذ محليًا، وتقدر تكتب الأمر."
                            else -> "حصل خطأ في المايك ($error)، جرب تاني."
                        }
                    }
                    override fun onResults(results: Bundle?) {
                        if (sessionExecuted) return
                        val options = results
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.filter { it.isNotBlank() }.orEmpty()
                        if (options.isEmpty()) {
                            // نتيجة نهائية فاضية بس فيه كلام مسموع جزئيًا: نفّذه
                            if (lastPartial.isNotBlank()) { executeHeard(lastPartial); return }
                            listening = false; level = 0f
                            transcript = ""; status = "ماسمعتش أمر واضح، دوس المايك وقول تاني."
                            return
                        }
                        // أحسن احتمال مفهوم كأمر، مش أول نتيجة وخلاص
                        val best = options.maxByOrNull { CommandEngine.score(it) } ?: options.first()
                        executeHeard(best)
                    }
                    override fun onPartialResults(partialResults: Bundle?) {
                        val options = partialResults
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.filter { it.isNotBlank() }.orEmpty()
                        val text = options.maxByOrNull { CommandEngine.score(it) }
                            ?: options.firstOrNull().orEmpty()
                        if (text.isNotBlank()) { lastPartial = text; transcript = text }
                    }
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
            }
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ar-EG")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "ar-EG")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
            // متقطعش الكلام بدري
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 1500L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1800L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L)
        }
        try {
            // ممنوع cancel() قبل startListening() على طول: الإلغاء غير متزامن
            // وممكن يلغي الجلسة الجديدة نفسها فيعدّي الكلام من غير تنفيذ.
            listening = true
            status = "بسمعك… قول أمرك."
            recognizer?.startListening(intent)
        } catch (e: Exception) {
            listening = false
            say("مش قادر أشغل المايك: ${e.message}")
        }
    }

    fun stopListening() {
        recognizer?.cancel()
        // لو قال أمر وبعدين داس إيقاف، نفّذ اللي اتسمع بدل ما يضيع
        if (!sessionExecuted && lastPartial.isNotBlank()) { executeHeard(lastPartial); return }
        listening = false; level = 0f; status = "وقفت الاستماع."
    }


    /** تشغيل الرسالة بصوت عالٍ على السبيكر أثناء المكالمة (أندرويد يمنع حقن الصوت في المكالمة). */
    fun sayOnSpeaker(text: String) {
        try {
            val am = getSystemService(AUDIO_SERVICE) as AudioManager
            if (Build.VERSION.SDK_INT >= 31) {
                val speaker = am.availableCommunicationDevices
                    .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                if (speaker != null) am.setCommunicationDevice(speaker)
            } else {
                @Suppress("DEPRECATION") am.isSpeakerphoneOn = true
            }
            am.setStreamVolume(
                AudioManager.STREAM_VOICE_CALL,
                am.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL), 0
            )
            am.setStreamVolume(
                AudioManager.STREAM_MUSIC,
                am.getStreamMaxVolume(AudioManager.STREAM_MUSIC), 0
            )
        } catch (_: Exception) {}
        reply = text
        if (ttsReady) {
            val params = Bundle()
            params.putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_MUSIC)
            params.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, params, "callmsg")
        } else {
            reply = "الصوت العربي مش جاهز على الجهاز. الرسالة: $text"
        }
    }

    /** بديل: رسالة صوتية ملف يتبعت واتساب (واتساب يمنع الإرسال التلقائي، تختار وتدوس إرسال). */
    fun shareVoiceMessage(text: String) {
        if (!ttsReady) { say("الصوت العربي مش جاهز على الجهاز ده."); return }
        val dir = File(cacheDir, "updates").apply { mkdirs() }
        val file = File(dir, "nobody-voice.wav")
        val r = tts?.synthesizeToFile(text, null, file, "voicefile")
        if (r != TextToSpeech.SUCCESS) { say("مش قادر أعمل ملف الصوت دلوقتي."); return }
        handler.postDelayed({
            if (!file.exists() || file.length() < 1000) {
                say("ملف الصوت لسه بيجهز، جرب تاني بعد ثواني."); return@postDelayed
            }
            val uri = FileProvider.getUriForFile(this, "com.eslam.nobodyai.fileprovider", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "audio/*"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (packageManager.getLaunchIntentForPackage("com.whatsapp") != null) {
                    setPackage("com.whatsapp")
                }
            }
            try {
                startActivity(Intent.createChooser(intent, "ابعت الرسالة الصوتية"))
                say("جهزت الرسالة الصوتية، اختار الشخص في واتساب ودوس إرسال.")
            } catch (e: Exception) { say("مش قادر أفتح المشاركة: ${e.message}") }
        }, 1800)
    }

    fun checkUpdate(silent: Boolean) {
        if (!silent) updateMsg = "بدور على تحديث…"
        Thread {
            val info = Updater.check(this)
            handler.post {
                updateInfo = info
                updateMsg = when {
                    info != null -> "في تحديث جديد ${info.version}"
                    silent -> ""
                    else -> "انت على أحدث إصدار (${Updater.currentVersion(this)})."
                }
            }
        }.start()
    }

    fun downloadUpdate() {
        val info = updateInfo ?: return
        downloadPct = 0
        Thread {
            val msg = Updater.downloadAndInstall(this, info) { pct ->
                handler.post { downloadPct = pct }
            }
            handler.post { downloadPct = -1; updateMsg = msg; say(msg) }
        }.start()
    }

    @Composable
    fun NobodyScreen() {
        val ctx = LocalContext.current
        val lifecycleOwner = LocalLifecycleOwner.current
        DisposableEffect(lifecycleOwner) {
            val obs = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) refreshTick++
            }
            lifecycleOwner.lifecycle.addObserver(obs)
            onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
        }
        val permLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions()
        ) { result ->
            val denied = result.filterValues { !it }.keys
            say(
                if (denied.isEmpty()) "تمام، الأذونات اتفعّلت."
                else "في أذونات لسه مش مفعّلة، بعض الأوامر مش هتشتغل من غيرها."
            )
            refreshTick++
        }

        // تأكيد حساس
        if (pendingTitle != null) {
            AlertDialog(
                onDismissRequest = { pendingTitle = null; pendingAction = null; say("اتلغى.") },
                containerColor = CardBg,
                title = { Text(pendingTitle ?: "", color = NeonCyan, fontWeight = FontWeight.Bold) },
                text = { Text(pendingText, color = Color.White) },
                confirmButton = {
                    Button(
                        onClick = {
                            val a = pendingAction
                            pendingTitle = null; pendingAction = null
                            a?.invoke()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = NeonGreen, contentColor = Color.Black)
                    ) { Text("أيوه، نفّذ", fontWeight = FontWeight.Bold) }
                },
                dismissButton = {
                    TextButton(onClick = { pendingTitle = null; pendingAction = null; say("اتلغى، مانفذتش حاجة.") }) {
                        Text("لأ، إلغاء", color = NeonCyan)
                    }
                }
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Bg)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // الأيقونة الأصلية كاملة من غير قص
            Image(
                painter = painterResource(R.drawable.nobody_icon),
                contentDescription = "NOBODY AI",
                contentScale = ContentScale.Fit,
                modifier = Modifier.size(170.dp).clip(RoundedCornerShape(24.dp))
            )
            Spacer(Modifier.height(8.dp))
            Text("NOBODY AI", color = NeonGreen, fontSize = 30.sp, fontWeight = FontWeight.ExtraBold)
            Text(
                "مساعدك الصوتي بالعربي المصري • إصدار ${Updater.currentVersion(ctx)}",
                color = NeonCyan, fontSize = 14.sp, textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(14.dp))

            VoiceCircle(listening = listening, level = level)
            Spacer(Modifier.height(10.dp))
            Text(status, color = Color.White, fontSize = 16.sp, textAlign = TextAlign.Center)
            if (transcript.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text("سمعتك: $transcript", color = NeonCyan, fontSize = 15.sp, textAlign = TextAlign.Center)
            }
            Spacer(Modifier.height(8.dp))
            Card(
                colors = CardDefaults.cardColors(containerColor = CardBg),
                modifier = Modifier.fillMaxWidth().border(1.dp, NeonGreen.copy(alpha = 0.5f), RoundedCornerShape(16.dp))
            ) {
                Text(reply, color = Color.White, fontSize = 16.sp, modifier = Modifier.padding(14.dp))
            }

            // كارت المكالمة بالنيابة
            PendingCallHolder.current?.let { pc ->
                val hit = pc.contacts.getOrNull(pc.index)
                Spacer(Modifier.height(12.dp))
                SectionCard("مكالمة بالنيابة (${pc.index + 1} من ${pc.contacts.size})") {
                    Text("هكلم: ${hit?.name ?: ""} (${hit?.number ?: ""})", color = Color.White, fontSize = 15.sp)
                    Spacer(Modifier.height(4.dp))
                    Text("الرسالة اللي هقولها على السبيكر:", color = NeonCyan, fontSize = 13.sp)
                    Text(pc.message, color = Color.White, fontSize = 15.sp)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "أندرويد بيمنع حقن صوتي جوه المكالمة، فبشغّله على السبيكر والمايك بيلقطه. متكتمش المايك وخلي التليفون قريب.",
                        color = NeonCyan, fontSize = 13.sp
                    )
                    Spacer(Modifier.height(6.dp))
                    NeonButton("اتصال الآن بـ ${hit?.name ?: ""}") {
                        CommandEngine.dialPending(this@MainActivity, this@MainActivity)
                    }
                    NeonButton("الطرف رد، شغّل الرسالة على السبيكر") { sayOnSpeaker(pc.message) }
                    NeonButton("ابعتها بدل كده رسالة صوتية واتساب") { shareVoiceMessage(pc.message) }
                    if (pc.index + 1 < pc.contacts.size) {
                        NeonButton("خلصت، اللي بعده: ${pc.contacts[pc.index + 1].name}") {
                            pc.index += 1; pc.called = false
                            PendingCallHolder.current = pc.copy()
                            say("جاهز أكلم ${pc.contacts[pc.index].name}. دوس اتصال الآن.")
                        }
                    }
                    NeonButton("إلغاء المكالمة بالنيابة") {
                        PendingCallHolder.current = null; say("لغيت المكالمة بالنيابة.")
                    }
                }
            }
            Spacer(Modifier.height(14.dp))

            Button(
                onClick = { if (listening) stopListening() else startListening() },
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (listening) Color(0xFFFF1744) else NeonGreen,
                    contentColor = if (listening) Color.White else Color.Black
                ),
                shape = CircleShape,
                modifier = Modifier.size(92.dp)
            ) {
                Icon(
                    if (listening) Icons.Filled.Stop else Icons.Filled.Mic,
                    contentDescription = "مايك", modifier = Modifier.size(44.dp)
                )
            }
            Text(if (listening) "دوس عشان توقف" else "دوس واتكلم", color = NeonCyan, fontSize = 13.sp)
            Spacer(Modifier.height(16.dp))

            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = typed, onValueChange = { typed = it },
                    label = { Text("أو اكتب أمرك هنا", color = NeonCyan) },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White, unfocusedTextColor = Color.White,
                        focusedBorderColor = NeonGreen, unfocusedBorderColor = NeonCyan
                    ),
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.size(8.dp))
                Button(
                    onClick = { if (typed.isNotBlank()) { runCommand(typed); typed = "" } },
                    colors = ButtonDefaults.buttonColors(containerColor = NeonCyan, contentColor = Color.Black)
                ) { Text("نفّذ", fontWeight = FontWeight.Bold) }
            }
            Spacer(Modifier.height(14.dp))

            Text("أمثلة سريعة (دوس عليها)", color = NeonGreen, fontWeight = FontWeight.Bold, fontSize = 16.sp)
            Spacer(Modifier.height(6.dp))
            val examples = listOf(
                "افتح واتساب", "افتح فيسبوك", "اقرا الإشعارات", "علي الصوت",
                "شغل الكشاف", "اقفل الكشاف", "الساعة كام", "البطارية كام", "مساعدة"
            )
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                examples.chunked(3).forEach { rowItems ->
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        rowItems.forEach { ex ->
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(CardBg)
                                    .border(1.dp, NeonCyan.copy(alpha = 0.6f), RoundedCornerShape(20.dp))
                                    .clickable { runCommand(ex) }
                                    .padding(horizontal = 12.dp, vertical = 8.dp)
                            ) { Text(ex, color = Color.White, fontSize = 13.sp) }
                        }
                    }
                }
            }
            Spacer(Modifier.height(18.dp))

            // حالة التفعيل
            key(refreshTick) {
                val notifOn = NotificationStore.isEnabled(ctx)
                val accOn = NobodyAccessibilityService.isEnabled(ctx)
                val overlayOn = Settings.canDrawOverlays(ctx)
                val micOn = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) ==
                    PackageManager.PERMISSION_GRANTED
                fun has(p: String) = ContextCompat.checkSelfPermission(ctx, p) ==
                    PackageManager.PERMISSION_GRANTED
                SectionCard("التفعيل والأذونات") {
                    StatusLine("المايك", micOn)
                    StatusLine("جهات الاتصال", has(Manifest.permission.READ_CONTACTS))
                    StatusLine("المكالمات", has(Manifest.permission.CALL_PHONE))
                    StatusLine("الرسايل SMS", has(Manifest.permission.SEND_SMS))
                    StatusLine("الكاميرا (للكشاف)", has(Manifest.permission.CAMERA))
                    StatusLine("قراءة الإشعارات", notifOn)
                    StatusLine("التحكم في الشاشة", accOn)
                    StatusLine("الزر العائم", overlayOn)
                    Spacer(Modifier.height(8.dp))
                    NeonButton("1) الأذونات الأساسية (مايك + جهات اتصال + مكالمات + SMS + كاميرا للكشاف)") {
                        permLauncher.launch(
                            arrayOf(
                                Manifest.permission.RECORD_AUDIO,
                                Manifest.permission.READ_CONTACTS,
                                Manifest.permission.CALL_PHONE,
                                Manifest.permission.SEND_SMS,
                                Manifest.permission.CAMERA,
                                Manifest.permission.POST_NOTIFICATIONS
                            )
                        )
                    }
                    NeonButton("إعدادات التطبيق (لو إذن اترفض قبل كده)") {
                        ctx.startActivity(
                            Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.parse("package:${ctx.packageName}")
                            )
                        )
                    }
                    Text(
                        "على أوبو/ColorOS: لو إذن مش راضي يتفعّل، من إعدادات التطبيق دي ادخل «الأذونات» وفعّل الكل، واسمح بـ«التشغيل في الخلفية» عشان الزر العائم والاستماع المستمر ميقفوش.",
                        color = NeonCyan, fontSize = 13.sp
                    )
                    NeonButton("2) تفعيل قراءة الإشعارات") {
                        ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                    }
                    NeonButton("3) تفعيل التحكم في الشاشة") {
                        ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    }
                    NeonButton(if (bubbleOn) "إيقاف الزر العائم" else "4) تشغيل الزر العائم") {
                        if (!Settings.canDrawOverlays(ctx)) {
                            ctx.startActivity(
                                Intent(
                                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    Uri.parse("package:${ctx.packageName}")
                                )
                            )
                            say("فعّل «الظهور فوق التطبيقات» لـ NOBODY AI وارجع دوس الزرار تاني.")
                        } else if (bubbleOn) {
                            ctx.stopService(Intent(ctx, FloatingBubbleService::class.java))
                            bubbleOn = false; say("وقفت الزر العائم.")
                        } else {
                            ctx.startService(Intent(ctx, FloatingBubbleService::class.java))
                            bubbleOn = true; say("الزر العائم شغال، دوس عليه من أي تطبيق وأنا أسمعك.")
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))

            SectionCard("خيارات") {
                ToggleRow("استماع مستمر في الخلفية", continuous) { v ->
                    continuous = v; Prefs.setContinuous(ctx, v)
                    if (v) {
                        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO)
                            != PackageManager.PERMISSION_GRANTED
                        ) {
                            continuous = false; Prefs.setContinuous(ctx, false)
                            say("فعّل إذن المايك الأول من الأذونات الأساسية.")
                        } else {
                            ContextCompat.startForegroundService(ctx, Intent(ctx, ContinuousVoiceService::class.java))
                            say("الاستماع المستمر شغال. ملحوظة: أندرويد ممكن يوقفه على بعض الأجهزة لتوفير البطارية.")
                        }
                    } else {
                        ctx.stopService(Intent(ctx, ContinuousVoiceService::class.java))
                        say("وقفت الاستماع المستمر.")
                    }
                }
                ToggleRow("انطق الإشعارات أول ما توصل", speakNotifs) { v ->
                    speakNotifs = v; Prefs.setSpeakNotifs(ctx, v)
                    say(if (v) "هنطق الإشعارات الجديدة." else "مش هنطق الإشعارات.")
                }
            }
            Spacer(Modifier.height(12.dp))

            SectionCard("الإشعارات الأخيرة") {
                val notifs = rememberNotifs(refreshTick)
                if (notifs.isEmpty()) {
                    Text(
                        "مفيش إشعارات مقروءة لسه. فعّل قراءة الإشعارات فوق، وأي إشعار جديد هيظهر هنا.",
                        color = Color.White, fontSize = 14.sp
                    )
                } else {
                    notifs.take(8).forEach { n ->
                        Text(
                            "• ${n.appLabel}: ${n.title} — ${n.text}" +
                                if (n.replyAction != null) "  (ينفع الرد عليه صوتيًا)" else "",
                            color = Color.White, fontSize = 14.sp,
                            modifier = Modifier.padding(vertical = 3.dp)
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                NeonButton("تحديث القائمة / اقراها صوتيًا") { refreshTick++; runCommand("اقرا الإشعارات") }
            }
            Spacer(Modifier.height(12.dp))

            SectionCard("التحديث") {
                Text("الإصدار الحالي: ${Updater.currentVersion(ctx)}", color = Color.White)
                if (updateMsg.isNotBlank()) Text(updateMsg, color = NeonCyan, fontSize = 14.sp)
                if (downloadPct >= 0) Text("بينزّل التحديث… $downloadPct%", color = NeonGreen)
                Spacer(Modifier.height(6.dp))
                if (updateInfo != null) {
                    NeonButton("نزّل وثبّت تحديث ${updateInfo!!.version} من جوه التطبيق") { downloadUpdate() }
                }
                NeonButton("دور على تحديث") { checkUpdate(silent = false) }
            }
            Spacer(Modifier.height(12.dp))

            SectionCard("إيه اللي أندرويد بيمنعه (بصراحة)") {
                Text(
                    "• الواي فاي والبلوتوث: أندرويد 10+ بيمنع التبديل المباشر، فبفتح لك اللوحة تبدّل منها.\n" +
                        "• المكالمة بالنيابة: أندرويد بيمنع حقن صوت TTS جوه مكالمة عادية، فبتصل وبشغّل الرسالة على السبيكر بعد الرد والمايك بيلقطها، أو أبعتها رسالة صوتية واتساب.\n" +
                        "• واتساب: بيمنع الإرسال التلقائي الكامل من بره، فبفتح المحادثة والرسالة جاهزة وانت تدوس إرسال. الرد من الإشعار بيتبعت مباشرة لو الإشعار فيه رد سريع.\n" +
                        "• التعرف على الصوت: على أغلب الأجهزة بيتم بخدمة جوجل وممكن يحتاج نت؛ تنفيذ الأوامر نفسه محلي من غير نت ولا سيرفرات.\n" +
                        "• الاستماع المستمر: النظام ممكن يوقفه لتوفير البطارية.\n" +
                        "• مفيش أي خدمة مدفوعة ولا اشتراك، ومش بجمع كلمات سر.",
                    color = Color.White, fontSize = 14.sp
                )
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    @Composable
    private fun rememberNotifs(tick: Int): List<NotifItem> =
        androidx.compose.runtime.remember(tick) { NotificationStore.all() }

    @Composable
    private fun VoiceCircle(listening: Boolean, level: Float) {
        val transition = rememberInfiniteTransition(label = "pulse")
        val pulse by transition.animateFloat(
            initialValue = 0.92f, targetValue = 1.08f,
            animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "pulse"
        )
        Box(Modifier.size(190.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val c = Offset(size.width / 2, size.height / 2)
                val base = size.minDimension / 2
                val scale = if (listening) pulse + level * 0.25f else 1f
                drawCircle(NeonCyan.copy(alpha = 0.25f), radius = base * 0.98f * scale, center = c, style = Stroke(3f))
                drawCircle(NeonGreen.copy(alpha = 0.7f), radius = base * 0.80f * scale, center = c, style = Stroke(5f))
                drawCircle(NeonCyan, radius = base * 0.60f * (if (listening) 1f + level * 0.3f else 1f), center = c, style = Stroke(4f))
                // أشرطة صوت
                val bars = 9
                for (i in 0 until bars) {
                    val x = c.x + (i - bars / 2) * base * 0.13f
                    val h = base * (0.12f + (if (listening) level else 0.08f) * (1f - kotlin.math.abs(i - bars / 2) * 0.12f))
                    drawLine(NeonGreen, Offset(x, c.y - h), Offset(x, c.y + h), strokeWidth = 6f)
                }
            }
        }
    }

    @Composable
    private fun SectionCard(title: String, content: @Composable () -> Unit) {
        Card(
            colors = CardDefaults.cardColors(containerColor = CardBg),
            modifier = Modifier.fillMaxWidth()
                .border(1.dp, NeonCyan.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
        ) {
            Column(Modifier.padding(14.dp)) {
                Text(title, color = NeonGreen, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Spacer(Modifier.height(8.dp))
                content()
            }
        }
    }

    @Composable
    private fun NeonButton(text: String, onClick: () -> Unit) {
        Button(
            onClick = onClick,
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0A2417), contentColor = NeonGreen),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                .border(1.dp, NeonGreen.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
        ) { Text(text, fontSize = 14.sp, textAlign = TextAlign.Center) }
    }

    @Composable
    private fun StatusLine(label: String, on: Boolean) {
        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(12.dp).clip(CircleShape)
                    .background(if (on) NeonGreen else Color(0xFFFF1744))
            )
            Spacer(Modifier.size(8.dp))
            Text("$label: ${if (on) "مفعّل" else "مش مفعّل"}", color = Color.White, fontSize = 14.sp)
        }
    }

    @Composable
    private fun ToggleRow(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
        Row(
            Modifier.fillMaxWidth().padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(label, color = Color.White, fontSize = 15.sp, modifier = Modifier.weight(1f))
            Switch(
                checked = value, onCheckedChange = onChange,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.Black, checkedTrackColor = NeonGreen,
                    uncheckedThumbColor = NeonCyan, uncheckedTrackColor = CardBg
                )
            )
        }
    }
}

@Composable
private fun key(tick: Int, content: @Composable () -> Unit) {
    androidx.compose.runtime.key(tick) { content() }
}
