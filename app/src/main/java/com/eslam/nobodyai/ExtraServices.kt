package com.eslam.nobodyai

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.ImageView
import androidx.core.app.NotificationCompat
import java.util.Locale
import kotlin.math.abs

/** زر عائم فوق التطبيقات: دوسة تفتح المساعد ويبدأ يسمع. */
class FloatingBubbleService : Service() {
    private var wm: WindowManager? = null
    private var bubble: ImageView? = null
    private var params: WindowManager.LayoutParams? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val size = (64 * resources.displayMetrics.density).toInt()
        val view = ImageView(this).apply {
            setImageResource(R.drawable.nobody_icon)
            scaleType = ImageView.ScaleType.CENTER_CROP
            contentDescription = "NOBODY AI"
        }
        val type = if (Build.VERSION.SDK_INT >= 26)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
        val lp = WindowManager.LayoutParams(
            size, size, type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START; x = 24; y = 300 }
        params = lp
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var moved = false
        view.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = lp.x; startY = lp.y; moved = false; true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (e.rawX - downX).toInt(); val dy = (e.rawY - downY).toInt()
                    if (abs(dx) > 12 || abs(dy) > 12) moved = true
                    lp.x = startX + dx; lp.y = startY + dy
                    try { wm?.updateViewLayout(view, lp) } catch (_: Exception) {}
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        startActivity(Intent(this, MainActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                            putExtra("listen", true)
                        })
                    }
                    true
                }
                else -> false
            }
        }
        bubble = view
        try { wm?.addView(view, lp) } catch (_: Exception) { stopSelf() }
    }

    override fun onDestroy() {
        try { bubble?.let { wm?.removeView(it) } } catch (_: Exception) {}
        bubble = null
        super.onDestroy()
    }
}

/**
 * استماع مستمر في الخلفية (خدمة أمامية بمايك).
 * ملحوظة أندرويد: النظام ممكن يوقف المايك في الخلفية على بعض الأجهزة،
 * والأوامر الحساسة بتفتح التطبيق للتأكيد بدل تنفيذها صامتة.
 */
class ContinuousVoiceService : Service(), AssistantUi {
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var running = false
    private var lastPartial = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("voice", "NOBODY AI بيستمع", NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notif: Notification = NotificationCompat.Builder(this, "voice")
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("NOBODY AI بيستمع")
            .setContentText("قول أمرك بالعربي. دوس هنا عشان تفتح التطبيق.")
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(7, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else startForeground(7, notif)

        tts = TextToSpeech(this) { st ->
            if (st == TextToSpeech.SUCCESS) tts?.language = Locale("ar", "EG")
        }
        running = true
        handler.post { startListening() }
    }

    private fun startListening() {
        if (!running) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) { stopSelf(); return }
        recognizer?.destroy()
        recognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onResults(results: Bundle?) {
                    val options = results
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.filter { it.isNotBlank() }.orEmpty()
                    val best = options.maxByOrNull { CommandEngine.score(it) }
                        ?: lastPartial.ifBlank { null }
                    if (!best.isNullOrBlank() && CommandEngine.score(best) > 0) {
                        CommandEngine.execute(this@ContinuousVoiceService, best, this@ContinuousVoiceService)
                    }
                    lastPartial = ""
                    restartSoon()
                }
                override fun onError(error: Int) {
                    // كلام جزئي مسموع وبعده خطأ بدل نتيجة نهائية: نفّذه، ميضيعش
                    val heard = lastPartial
                    lastPartial = ""
                    if (heard.isNotBlank() && CommandEngine.score(heard) > 0) {
                        CommandEngine.execute(this@ContinuousVoiceService, heard, this@ContinuousVoiceService)
                    }
                    restartSoon()
                }
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onPartialResults(partialResults: Bundle?) {
                    val text = partialResults
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull().orEmpty()
                    if (text.isNotBlank()) lastPartial = text
                }
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ar-EG")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "ar-EG")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1800L)
        }
        try { recognizer?.startListening(intent) } catch (_: Exception) { restartSoon() }
    }

    private fun restartSoon() {
        if (!running) return
        handler.postDelayed({ startListening() }, 900)
    }

    override fun say(text: String) {
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "cmd")
    }

    override fun stopSpeaking() { tts?.stop() }

    override fun confirm(title: String, text: String, action: () -> Unit) {
        // حساس: نفتح التطبيق ونعيد تنفيذ الأمر هناك عشان التأكيد يظهر على الشاشة
        say("محتاج تأكيدك على الشاشة.")
        startActivity(Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra("pending_title", title)
            putExtra("pending_text", text)
            PendingConfirmHolder.action = action
        })
    }

    override fun onDestroy() {
        running = false
        handler.removeCallbacksAndMessages(null)
        recognizer?.destroy(); recognizer = null
        tts?.stop(); tts?.shutdown(); tts = null
        super.onDestroy()
    }
}

object PendingConfirmHolder {
    @Volatile var action: (() -> Unit)? = null
}
