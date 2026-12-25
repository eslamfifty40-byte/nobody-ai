package com.eslam.nobodyai

import android.Manifest
import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import android.telephony.SmsManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** واجهة الرد على المستخدم: كلام، عرض، وتأكيد قبل الحساس. */
interface AssistantUi {
    fun say(text: String)
    fun confirm(title: String, text: String, action: () -> Unit)
    fun stopSpeaking() {}
}

object Prefs {
    fun get(ctx: Context) = ctx.getSharedPreferences("nobody", Context.MODE_PRIVATE)
    fun continuous(ctx: Context) = get(ctx).getBoolean("continuous", false)
    fun setContinuous(ctx: Context, v: Boolean) = get(ctx).edit().putBoolean("continuous", v).apply()
    fun speakNotifs(ctx: Context) = get(ctx).getBoolean("speak_notifs", false)
    fun setSpeakNotifs(ctx: Context, v: Boolean) = get(ctx).edit().putBoolean("speak_notifs", v).apply()
}

fun normalizeAr(s: String): String {
    var t = s.lowercase(Locale.ROOT).trim()
    // أرقام عربية مشرقية -> إنجليزية
    t = t.map { c -> if (c in '٠'..'٩') ('0' + (c - '٠')) else c }.joinToString("")
    t = t.replace(Regex("[ً-ٰٟـ]"), "")
    t = t.replace('إ', 'ا').replace('أ', 'ا').replace('آ', 'ا')
        .replace('ة', 'ه').replace('ى', 'ي').replace('ؤ', 'و').replace('ئ', 'ي')
    t = t.replace(Regex("[؟?!.,،؛:\"'«»()\\[\\]]"), " ")
    t = t.replace(Regex("\\s+"), " ").trim()
    return t
}

/**
 * تنضيف الأمر المنطوق قبل الفهم: شيل كلمات النداء والمجاملة،
 * ووحّد صيغ الأفعال المصرية (افتحلي/شغلي/ولّع...) لصيغة واحدة.
 */
fun preprocessAr(t0: String): String {
    var t = " $t0 "
    val fillers = listOf(
        " يا نوبادي ", " نوبادي ", " يا nobody ", " nobody ", " يا مساعد ",
        " لو سمحت ", " من فضلك ", " بسرعه ", " حالا ", " دلوقتي ", " يلا ",
        " ممكن ", " عايزك ", " عاوزك ", " عايز ", " عاوز "
    )
    for (f in fillers) t = t.replace(f, " ")
    t = t.trim().replace(Regex("\\s+"), " ")
    // صيغ فعل + ضمير -> الفعل الأساسي
    val verbMap = linkedMapOf(
        "افتحلي" to "افتح", "افتح لي" to "افتح", "افتح ليا" to "افتح",
        "شغلي" to "شغل", "شغل لي" to "شغل", "شغل ليا" to "شغل",
        "ولع" to "شغل", "نور" to "شغل", "اضوي" to "شغل",
        "اقفلي" to "اقفل", "اطفيلي" to "اطفي", "طفي" to "اطفي",
        "عليلي" to "علي", "وطيلي" to "وطي",
        "اتصلي" to "اتصل", "كلملي" to "كلم",
        "ابعتلي" to "ابعت", "ابعثلي" to "ابعت", "ابعث" to "ابعت", "ارسل" to "ابعت",
        "اقرالي" to "اقرا", "اقرا لي" to "اقرا", "اقرأ" to "اقرا",
        "خش" to "افتح", "ادخل" to "افتح", "روح" to "افتح"
    )
    for ((k, v) in verbMap) {
        if (t == k || t.startsWith("$k ")) t = v + t.removePrefix(k)
    }
    // "افتح على/علي واتساب" و"خش علي فيسبوك"
    t = t.replace(Regex("^(افتح|شغل) (علي|على) "), "$1 ")
    return t.trim()
}

data class ContactHit(val name: String, val number: String)

/** مكالمة بالنيابة: اتصال حقيقي + رسالة صوتية على السبيكر بعد الرد. */
data class PendingCall(
    val contacts: List<ContactHit>,
    val message: String,
    var index: Int = 0,
    var called: Boolean = false
)
object PendingCallHolder {
    var current by mutableStateOf<PendingCall?>(null)
}

/** حالة الكشاف الحقيقية من النظام، عشان «الكشاف» لوحدها تبدّل صح. */
object TorchState {
    @Volatile var isOn: Boolean = false
    @Volatile var cameraId: String? = null
    @Volatile private var registered = false
    fun ensureCallback(cm: CameraManager) {
        if (registered) return
        registered = true
        try {
            cm.registerTorchCallback(object : CameraManager.TorchCallback() {
                override fun onTorchModeChanged(id: String, enabled: Boolean) {
                    if (cameraId == null || cameraId == id) isOn = enabled
                }
                override fun onTorchModeUnavailable(id: String) {
                    if (cameraId == id) isOn = false
                }
            }, null)
        } catch (_: Exception) { registered = false }
    }
}

object CommandEngine {

    /** تطبيق معروف: أسماؤه المنطوقة بالعربي والإنجليزي + باكدجاته + اسمه للعرض. */
    data class KnownApp(val aliases: List<String>, val packages: List<String>, val display: String)

    private val knownApps: List<KnownApp> = listOf(
        KnownApp(listOf("واتساب", "الواتساب", "واتس", "الواتس", "whatsapp", "whats app"),
            listOf("com.whatsapp", "com.whatsapp.w4b"), "واتساب"),
        KnownApp(listOf("فيسبوك", "الفيسبوك", "فيس بوك", "الفيس بوك", "فيس", "الفيس", "فايسبوك", "facebook", "face book"),
            listOf("com.facebook.katana", "com.facebook.lite"), "فيسبوك"),
        KnownApp(listOf("يوتيوب", "اليوتيوب", "يو تيوب", "youtube", "you tube"),
            listOf("com.google.android.youtube"), "يوتيوب"),
        KnownApp(listOf("تليجرام", "التليجرام", "تيليجرام", "تلجرام", "telegram"),
            listOf("org.telegram.messenger", "org.telegram.messenger.web"), "تليجرام"),
        KnownApp(listOf("انستجرام", "الانستجرام", "انستغرام", "انستا", "الانستا", "instagram", "insta"),
            listOf("com.instagram.android"), "انستجرام"),
        KnownApp(listOf("تيك توك", "تيكتوك", "التيك توك", "tiktok", "tik tok"),
            listOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill"), "تيك توك"),
        KnownApp(listOf("ماسنجر", "الماسنجر", "مسنجر", "messenger"),
            listOf("com.facebook.orca"), "ماسنجر"),
        KnownApp(listOf("جيميل", "الجيميل", "الايميل", "البريد", "gmail"),
            listOf("com.google.android.gm"), "جيميل"),
        KnownApp(listOf("كروم", "الكروم", "المتصفح", "chrome"),
            listOf("com.android.chrome"), "كروم"),
        KnownApp(listOf("الخرايط", "خرايط", "الخرائط", "جوجل مابس", "maps"),
            listOf("com.google.android.apps.maps"), "الخرايط"),
        KnownApp(listOf("الكاميرا", "كاميرا", "camera"),
            listOf("com.oplus.camera", "com.coloros.camera", "com.android.camera2", "com.google.android.GoogleCamera"), "الكاميرا"),
        KnownApp(listOf("المعرض", "معرض", "الصور", "الاستوديو", "photos", "gallery"),
            listOf("com.coloros.gallery3d", "com.oplus.gallery", "com.google.android.apps.photos"), "المعرض"),
        KnownApp(listOf("الاعدادات", "اعدادات", "settings"),
            listOf("com.android.settings"), "الإعدادات"),
        KnownApp(listOf("المنبه", "منبه", "الساعه", "ساعه", "clock", "alarm"),
            listOf("com.coloros.alarmclock", "com.oplus.alarmclock", "com.google.android.deskclock", "com.android.deskclock"), "الساعة"),
        KnownApp(listOf("الحاسبه", "حاسبه", "الاله الحاسبه", "calculator"),
            listOf("com.coloros.calculator", "com.oplus.calculator", "com.google.android.calculator", "com.android.calculator2"), "الحاسبة"),
        KnownApp(listOf("جهات الاتصال", "الاسماء", "contacts"),
            listOf("com.coloros.contacts", "com.oplus.contacts", "com.google.android.contacts", "com.android.contacts"), "جهات الاتصال"),
        KnownApp(listOf("الرسايل", "الرسائل", "رسايل", "messages", "sms"),
            listOf("com.coloros.mms", "com.oplus.mms", "com.google.android.apps.messaging", "com.android.mms"), "الرسايل"),
        KnownApp(listOf("التليفون", "الهاتف", "المكالمات", "phone", "dialer"),
            listOf("com.coloros.dialer", "com.oplus.dialer", "com.google.android.dialer", "com.android.dialer"), "التليفون"),
        KnownApp(listOf("الملفات", "مدير الملفات", "files"),
            listOf("com.coloros.filemanager", "com.oplus.filemanager", "com.google.android.apps.nbu.files", "com.android.documentsui"), "الملفات"),
        KnownApp(listOf("متجر بلاي", "جوجل بلاي", "المتجر", "بلاي ستور", "play store"),
            listOf("com.android.vending"), "متجر بلاي"),
        KnownApp(listOf("تويتر", "التويتر", "اكس", "twitter"),
            listOf("com.twitter.android"), "تويتر"),
        KnownApp(listOf("سناب شات", "سناب", "snapchat"),
            listOf("com.snapchat.android"), "سناب شات"),
        KnownApp(listOf("سبوتيفاي", "spotify"), listOf("com.spotify.music"), "سبوتيفاي"),
        KnownApp(listOf("نتفليكس", "netflix"), listOf("com.netflix.mediaclient"), "نتفليكس"),
        KnownApp(listOf("انستاباي", "instapay"), listOf("com.egyptianbanks.instapay"), "إنستاباي"),
        KnownApp(listOf("ماي فودافون", "فودافون", "vodafone"), listOf("com.emeint.android.myservices"), "ماي فودافون"),
        KnownApp(listOf("اوبر", "uber"), listOf("com.ubercab"), "أوبر"),
        KnownApp(listOf("كريم", "careem"), listOf("com.careem.acma"), "كريم"),
        KnownApp(listOf("طلبات", "talabat"), listOf("com.talabat"), "طلبات"),
        KnownApp(listOf("امازون", "amazon"), listOf("com.amazon.mShop.android.shopping"), "أمازون"),
        KnownApp(listOf("نون", "noon"), listOf("com.noon.buyerapp"), "نون"),
        KnownApp(listOf("جوميا", "jumia"), listOf("com.jumia.android"), "جوميا")
    )

    private fun stripAppName(name: String): String {
        var n = name.trim()
        for (p in listOf("تطبيق ", "برنامج ", "ابليكشن ", "app ")) n = n.removePrefix(p).trim()
        return n
    }

    private fun matchKnownApp(nameNorm: String): KnownApp? {
        val n = stripAppName(nameNorm)
        if (n.isBlank()) return null
        // تطابق تام الأول، وبعدين احتواء
        for (app in knownApps) if (app.aliases.any { it == n }) return app
        for (app in knownApps) if (app.aliases.any { a ->
                a.length >= 4 && (n == a || n.startsWith("$a ") || n.endsWith(" $a") ||
                    n.contains(" $a ") || (n.length >= 4 && a.contains(n)))
            }) return app
        return null
    }

    /**
     * درجة فهم الأمر من غير تنفيذ — عشان نختار أحسن احتمال من نتائج
     * التعرف الصوتي بدل أول نتيجة وخلاص.
     */
    fun score(rawOriginal: String): Int {
        val t = preprocessAr(normalizeAr(rawOriginal))
        if (t.isBlank()) return 0
        var s = 0
        val verbs = listOf("افتح", "شغل", "اقفل", "اطفي", "اتصل", "كلم", "ابعت", "اقرا",
            "علي", "وطي", "دوس", "اكتب", "مرر", "ارجع", "مساعده")
        if (verbs.any { t == it || t.startsWith("$it ") }) s += 3
        if (matchKnownApp(t.removePrefix("افتح ").removePrefix("شغل ").trim()) != null) s += 4
        if (listOf("الكشاف", "كشاف", "الفلاش", "فلاش", "الصوت", "الاشعارات", "البطاريه",
                "الساعه كام", "المنبه", "المؤقت", "الواي فاي", "البلوتوث").any { t.contains(it) }) s += 3
        if (t.contains(" وقول") || t.contains(" قول ")) s += 2
        return s
    }

    /** تنفيذ آمن: أي استثناء يتحول لرد واضح، ممنوع الأمر يعدّي في صمت. */
    fun execute(ctx: Context, rawOriginal: String, ui: AssistantUi) {
        try {
            executeInternal(ctx, rawOriginal, ui)
        } catch (e: Exception) {
            ui.say("سمعت «${rawOriginal.trim()}» بس حصل عطل وأنا بنفذ: ${e.message ?: "خطأ غير معروف"}. جرب تاني.")
        }
    }

    /**
     * تصنيف الأمر من غير تنفيذ (نفس ترتيب execute للأوامر الأساسية) —
     * عشان اختبارات الـparser المحلية تتأكد إن كل أمر مسموع بيتصنف صح.
     */
    fun classify(rawOriginal: String): String {
        val t = preprocessAr(normalizeAr(rawOriginal.trim()))
        if (t.isBlank()) return "empty"
        if (t.contains("مساعده")) return "help"
        if (t.contains("الساعه كام") || t == "الساعه" || t.contains("كام الساعه")) return "time"
        if (t.contains("البطاريه") || t.contains("بطاريه")) return "battery"
        if (t.contains("علي الصوت") || t.contains("زود الصوت") || t == "علي") return "volume_up"
        if (t.contains("وطي الصوت") || t.contains("قلل الصوت") || t == "وطي") return "volume_down"
        val torchWords = listOf("الكشاف", "كشاف", "الفلاش", "فلاش")
        if (torchWords.any { t.contains(it) }) {
            return if (t.contains("اطفي") || t.contains("اقفل") || t.contains("طفي")) "torch_off" else "torch_on"
        }
        if (t.contains("الاشعارات") && (t.contains("اقرا") || t.contains("ايه"))) return "notifications"
        if ((t.startsWith("اتصل") || t.startsWith("كلم")) && t.contains(" وقول")) return "call_with_message"
        if (t.startsWith("ابعت")) return "send"
        if (t.startsWith("اتصل") || t.startsWith("كلم")) return "call"
        if (t.startsWith("افتح") || t.startsWith("شغل")) {
            val name = stripAppName(t.removePrefix("افتح").removePrefix("شغل").trim())
            val app = matchKnownApp(name)
            return if (app != null) "open_app:${app.display}" else "open_app:$name"
        }
        matchKnownApp(t)?.let { return "open_app:${it.display}" }
        return "unknown"
    }

    private fun executeInternal(ctx: Context, rawOriginal: String, ui: AssistantUi) {
        val raw = rawOriginal.trim()
        if (raw.isEmpty()) { ui.say("ماسمعتش أمر. قول تاني."); return }
        val t = preprocessAr(normalizeAr(raw))

        // إيقاف الكلام
        if (t in listOf("اسكت", "وقف", "كفايه", "بس", "stop", "اسكت خالص")) {
            ui.stopSpeaking(); ui.say("حاضر."); return
        }

        // مساعدة
        if (t.contains("مساعده") || t.contains("بتعمل ايه") || t.contains("اوامر")) {
            ui.say("تقدر تقول: افتح واتساب، اتصل بفلان، اتصل بفلان وقوله كذا وأنا أكلمه بالنيابة على السبيكر بعد ما يرد، ابعت واتساب لفلان قول كذا، اقرا الاشعارات، رد على اخر اشعار قول كذا، علي الصوت، وطي الصوت، شغل الكشاف، الساعه كام، البطاريه كام، ارجع، روح للهوم، دوس على كذا، حط منبه الساعه سبعه الصبح.")
            return
        }

        // وقت / تاريخ / بطارية
        if (t.contains("الساعه كام") || t == "الوقت" || t.contains("كام الساعه") ||
            t.contains("الوقت كام") || t == "الساعه") {
            val f = SimpleDateFormat("h:mm a", Locale("ar", "EG"))
            ui.say("الساعة دلوقتي " + f.format(Date())); return
        }
        if (t.contains("النهارده ايه") || t.contains("التاريخ") || t.contains("يوم ايه")) {
            val f = SimpleDateFormat("EEEE d MMMM yyyy", Locale("ar", "EG"))
            ui.say("النهارده " + f.format(Date())); return
        }
        if (t.contains("البطاريه") || t.contains("الشحن كام") || t.contains("بطاريه")) {
            val bm = ctx.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            val lvl = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            ui.say(if (lvl in 0..100) "البطارية $lvl في المية." else "مش قادر أقرأ البطارية دلوقتي.")
            return
        }

        // صوت
        if (t.contains("اعلي صوت") || t.contains("اخر الصوت") || t.contains("اقصي صوت") ||
            t.contains("الصوت علي الاخر") || t.contains("الصوت على الاخر")) { volumeMax(ctx); ui.say("الصوت على الآخر."); return }
        if (t.contains("علي الصوت") || t.contains("زود الصوت") || t.contains("ارفع الصوت") ||
            t.contains("كبر الصوت") || t == "علي" || t.contains("الصوت عالي")) { volume(ctx, 2); ui.say("عليت الصوت."); return }
        if (t.contains("وطي الصوت") || t.contains("قلل الصوت") || t.contains("نزل الصوت") ||
            t.contains("صغر الصوت") || t == "وطي" || t.contains("الصوت واطي")) { volume(ctx, -2); ui.say("وطيت الصوت."); return }
        if (t.contains("اكتم") || t.contains("كتم الصوت") || t.contains("صامت") ||
            t.contains("اقفل الصوت") || t.contains("شيل الصوت")) { volumeMute(ctx); ui.say("كتمت الصوت."); return }

        // كشاف: كل صيغ النطق المحتملة، و«الكشاف» لوحدها تبدّل الحالة
        val torchWords = listOf("الكشاف", "كشاف", "الكشف", "الفلاش", "فلاش", "اللمبه", "لمبه")
        val lightVerb = t.startsWith("شغل") || t.startsWith("افتح") ||
            t.startsWith("اقفل") || t.startsWith("اطفي")
        if (torchWords.any { t.contains(it) } ||
            (lightVerb && (t.contains("النور") || t.contains("الضوء") || t.contains("الضي")))) {
            val off = t.contains("اطفي") || t.contains("اقفل") || t.contains("طفي") || t.contains("شيل")
            val onWords = t.contains("شغل") || t.contains("افتح") || t.contains("ولع")
            ui.say(
                when {
                    off -> setTorch(ctx, false)
                    onWords -> setTorch(ctx, true)
                    else -> setTorch(ctx, !TorchState.isOn)
                }
            )
            return
        }

        // إشعارات
        if (t.contains("اقرا الاشعارات") || t.contains("اقرا التنبيهات") ||
            (t.contains("الاشعارات") || t.contains("التنبيهات")) &&
            (t.contains("اقرا") || t.contains("ايه") || t.contains("اخر") || t.contains("جديده"))) {
            ui.say(NotificationStore.summary()); return
        }
        if (t.startsWith("رد علي") || t.startsWith("رد على") || t.contains("رد علي اخر اشعار") || t.contains("رد على اخر اشعار")) {
            val msg = extractAfterSay(raw)
            if (msg.isNullOrBlank()) { ui.say("قول: رد على آخر إشعار قول وبعدها الرسالة."); return }
            val last = NotificationStore.lastReplyable()
            if (last == null) {
                ui.say("مفيش إشعار قابل للرد. اتأكد إنك مفعّل قراءة الإشعارات لـ NOBODY AI من الإعدادات، وإن الإشعار نفسه فيه زرار رد.")
                return
            }
            ui.confirm("تأكيد الرد", "هرد على ${last.appLabel} (${last.title}) برسالة:\n$msg") {
                ui.say(NotificationStore.reply(ctx, last, msg))
            }
            return
        }
        if (t.contains("افتح اخر اشعار") || t.contains("افتح المحادثه")) {
            ui.say(NotificationStore.openLast(ctx)); return
        }

        // تحكم في الشاشة (Accessibility)
        val acc = NobodyAccessibilityService.instance
        if (t == "ارجع" || t == "رجوع") { ui.say(if (acc?.goBack() == true) "رجعت." else needAcc()); return }
        if (t.contains("الهوم") || t.contains("الشاشه الرئيسيه") || t == "الرئيسيه") { ui.say(if (acc?.goHome() == true) "تمام." else needAcc()); return }
        if (t.contains("التطبيقات الاخيره") || t.contains("الاخيره")) { ui.say(if (acc?.goRecents() == true) "تمام." else needAcc()); return }
        if (t.contains("افتح الاشعارات") || t.contains("نزل الستاره")) { ui.say(if (acc?.openShade() == true) "تمام." else needAcc()); return }
        if (t.contains("سكرين شوت") || t.contains("خد صوره للشاشه")) { ui.say(if (acc?.screenshot() == true) "خدت سكرين شوت." else needAcc()); return }
        if (t.contains("اقفل الشاشه") || t.contains("قفل الشاشه")) { ui.say(if (acc?.lock() == true) "قفلت الشاشة." else needAcc()); return }
        if (t.startsWith("دوس علي") || t.startsWith("دوس على") || t.startsWith("اضغط علي") || t.startsWith("اضغط على")) {
            val target = raw.substringAfter("على").substringAfter("علي").trim().trim('"')
            if (acc == null) { ui.say(needAcc()); return }
            ui.say(if (acc.clickText(target)) "دوست على $target." else "مش لاقي «$target» على الشاشة دلوقتي.")
            return
        }
        if (t.startsWith("اكتب ")) {
            val text = raw.removePrefix("اكتب").trim()
            if (acc == null) { ui.say(needAcc()); return }
            ui.say(if (acc.typeText(text)) "كتبت." else "مفيش خانة كتابة مفتوحة. دوس على الخانة الأول.")
            return
        }
        if (t.contains("مرر لتحت") || t.contains("انزل تحت") || t.contains("سكرول لتحت")) { ui.say(if (acc?.scroll(true) == true) "تمام." else needAcc()); return }
        if (t.contains("مرر لفوق") || t.contains("اطلع فوق") || t.contains("سكرول لفوق")) { ui.say(if (acc?.scroll(false) == true) "تمام." else needAcc()); return }

        // منبه / مؤقت
        if (t.contains("منبه")) {
            val hour = extractNumber(t)
            if (hour == null) { ui.say("قول: حط منبه الساعة سبعة الصبح."); return }
            var h = hour % 24
            if ((t.contains("بالليل") || t.contains("مساء") || t.contains("العصر") || t.contains("المغرب")) && h < 12) h += 12
            val intent = Intent(AlarmClock.ACTION_SET_ALARM)
                .putExtra(AlarmClock.EXTRA_HOUR, h)
                .putExtra(AlarmClock.EXTRA_MINUTES, 0)
                .putExtra(AlarmClock.EXTRA_MESSAGE, "NOBODY AI")
                .putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try { ctx.startActivity(intent); ui.say("فتحت المنبه على الساعة $h، أكّد الحفظ من شاشة المنبه.") }
            catch (e: Exception) { ui.say("مفيش تطبيق منبه يقبل الأمر ده على التليفون.") }
            return
        }
        if (t.contains("مؤقت") || t.contains("تايمر")) {
            val mins = extractNumber(t)
            if (mins == null) { ui.say("قول: حط مؤقت خمس دقايق."); return }
            val intent = Intent(AlarmClock.ACTION_SET_TIMER)
                .putExtra(AlarmClock.EXTRA_LENGTH, mins * 60)
                .putExtra(AlarmClock.EXTRA_MESSAGE, "NOBODY AI")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try { ctx.startActivity(intent); ui.say("فتحت المؤقت $mins دقيقة، أكّد من الشاشة.") }
            catch (e: Exception) { ui.say("مفيش تطبيق مؤقت يقبل الأمر ده.") }
            return
        }

        // واي فاي / بلوتوث / إضاءة: أندرويد بيمنع التبديل المباشر من أندرويد 10
        if (t.contains("الواي فاي") || t.contains("وايفاي") || t.contains("wifi")) {
            try {
                ctx.startActivity(Intent(Settings.Panel.ACTION_WIFI).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                ui.say("فتحت لوحة الواي فاي. أندرويد بيمنع أي تطبيق يفتح ويقفل الواي فاي مباشرة، فبدّل من اللوحة دي.")
            } catch (e: Exception) {
                ctx.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                ui.say("فتحت إعدادات الواي فاي، بدّل من هناك لأن أندرويد بيمنع التبديل المباشر.")
            }
            return
        }
        if (t.contains("البلوتوث") || t.contains("bluetooth")) {
            ctx.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            ui.say("فتحت إعدادات البلوتوث. أندرويد بيمنع التبديل المباشر من التطبيقات.")
            return
        }
        if (t.contains("الاضاءه") || t.contains("السطوع")) {
            ctx.startActivity(Intent(Settings.ACTION_DISPLAY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            ui.say("فتحت إعدادات الشاشة عشان تظبط الإضاءة.")
            return
        }

        // اتصال بالنيابة: اتصل بفلان (وفلان) وقوله/قولهم كذا
        if ((t.startsWith("اتصل") || t.startsWith("كلم")) &&
            (t.contains(" وقول") || t.contains(" وقوله") || t.contains(" وقولهم") ||
             t.contains(" وبلغه") || t.contains(" وبلغهم") || t.contains(" وقول له"))
        ) {
            handleCallWithMessage(ctx, raw, t, ui); return
        }

        // إرسال واتساب / رسالة
        if (t.startsWith("ابعت") || t.startsWith("ابعث") || t.startsWith("ارسل")) {
            handleSend(ctx, raw, t, ui); return
        }

        // اتصال
        if (t.startsWith("اتصل") || t.startsWith("كلم") || t.startsWith("رن علي") || t.startsWith("رن على")) {
            handleCall(ctx, raw, t, ui); return
        }

        // فتح تطبيق
        if (t.startsWith("افتح") || t.startsWith("شغل")) {
            val name = stripAppName(t.removePrefix("افتح").removePrefix("شغل").trim())
            if (name.isBlank()) { ui.say("افتح إيه؟ قول اسم التطبيق، زي: افتح فيسبوك."); return }
            ui.say(openApp(ctx, name)); return
        }

        // اسم تطبيق لوحده من غير فعل: «فيسبوك» / «واتساب»
        matchKnownApp(t)?.let { ui.say(openApp(ctx, t)); return }

        // كاميرا مباشرة
        if (t.contains("صور") && t.contains("كاميرا")) {
            try {
                ctx.startActivity(Intent(MediaStore.ACTION_IMAGE_CAPTURE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                ui.say("فتحت الكاميرا.")
            } catch (e: Exception) { ui.say("مش قادر أفتح الكاميرا.") }
            return
        }

        ui.say("سمعتك بتقول «$raw» ومش فاهم الأمر ده. جرب تقول: افتح فيسبوك، شغل الكشاف، علي الصوت، اقرا الإشعارات، أو قول «مساعدة».")
    }

    private fun needAcc() = "فعّل خدمة التحكم في الشاشة الأول: من التطبيق دوس «تفعيل التحكم في الشاشة» وفعّل NOBODY AI من إعدادات إمكانية الوصول."

    private fun volume(ctx: Context, steps: Int) {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val dir = if (steps > 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
        repeat(kotlin.math.abs(steps)) { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, AudioManager.FLAG_SHOW_UI) }
    }
    private fun volumeMax(ctx: Context) {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.setStreamVolume(AudioManager.STREAM_MUSIC, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC), AudioManager.FLAG_SHOW_UI)
    }
    private fun volumeMute(ctx: Context) {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
    }

    private fun setTorch(ctx: Context, on: Boolean): String {
        return try {
            val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            TorchState.ensureCallback(cm)
            // الكاميرات اللي فيها فلاش، الخلفية الأول
            val ids = cm.cameraIdList.filter { cid ->
                try {
                    cm.getCameraCharacteristics(cid)
                        .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                } catch (_: Exception) { false }
            }.sortedByDescending { cid ->
                try {
                    cm.getCameraCharacteristics(cid).get(CameraCharacteristics.LENS_FACING) ==
                        CameraCharacteristics.LENS_FACING_BACK
                } catch (_: Exception) { false }
            }
            if (ids.isEmpty()) return "التليفون ده مفيهوش كشاف متاح."
            var lastError: String? = null
            for (id in ids) {
                try {
                    cm.setTorchMode(id, on)
                    TorchState.isOn = on
                    TorchState.cameraId = id
                    return if (on) "شغلت الكشاف." else "طفيت الكشاف."
                } catch (e: Exception) {
                    lastError = e.message
                }
            }
            "مش قادر ${if (on) "أشغل" else "أطفي"} الكشاف دلوقتي" +
                (if (lastError.isNullOrBlank()) "." else ": $lastError") +
                " اتأكد إن الكاميرا مش مفتوحة في تطبيق تاني، وإنك مديني إذن الكاميرا من «الأذونات الأساسية»."
        } catch (e: Exception) {
            "مش قادر أوصل للكشاف: ${e.message}"
        }
    }

    fun openApp(ctx: Context, nameNorm: String): String {
        val pm = ctx.packageManager
        fun launch(pkg: String): Boolean {
            val intent = pm.getLaunchIntentForPackage(pkg) ?: return false
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return try { ctx.startActivity(intent); true } catch (_: Exception) { false }
        }
        fun installed(pkg: String): Boolean = try {
            pm.getPackageInfo(pkg, 0); true
        } catch (_: Exception) { false }

        // 1) أسماء معروفة بكل صيغها
        matchKnownApp(nameNorm)?.let { app ->
            for (pkg in app.packages) if (launch(pkg)) return "فتحت ${app.display}."
            return if (app.packages.any { installed(it) }) {
                "${app.display} مثبت بس مش بيفتح، ممكن يكون معطّل من الإعدادات."
            } else {
                "تطبيق ${app.display} مش مثبت على التليفون، فمش هفتحه من المتصفح."
            }
        }
        // 2) بحث في التطبيقات المثبتة بالاسم، بأحسن تطابق
        val name = stripAppName(nameNorm).removePrefix("ال")
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = try { pm.queryIntentActivities(main, 0) } catch (_: Exception) { emptyList() }
        var bestLabel: String? = null
        var bestPkg: String? = null
        var bestScore = 0
        for (ri in apps) {
            val label = ri.loadLabel(pm).toString()
            val ln = normalizeAr(label).removePrefix("ال")
            val sc = when {
                ln == name -> 100
                ln.startsWith(name) && name.length >= 3 -> 80
                ln.contains(name) && name.length >= 3 -> 60
                name.contains(ln) && ln.length >= 3 -> 40
                else -> 0
            }
            if (sc > bestScore) {
                bestScore = sc; bestLabel = label; bestPkg = ri.activityInfo.packageName
            }
        }
        if (bestPkg != null && launch(bestPkg)) return "فتحت $bestLabel."
        return "مش لاقي تطبيق اسمه «$nameNorm» مثبت على التليفون."
    }

    private fun appLabel(ctx: Context, pkg: String): String = try {
        val pm = ctx.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) { pkg }

    fun findContact(ctx: Context, nameNorm: String): ContactHit? {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null
        val uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
        val proj = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )
        var exact: ContactHit? = null
        var partial: ContactHit? = null
        ctx.contentResolver.query(uri, proj, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(0) ?: continue
                val number = c.getString(1) ?: continue
                val nn = normalizeAr(name)
                if (nn == nameNorm) { exact = ContactHit(name, number); break }
                if (partial == null && (nn.contains(nameNorm) || nameNorm.contains(nn)) && nameNorm.length >= 2) {
                    partial = ContactHit(name, number)
                }
            }
        }
        return exact ?: partial
    }


    private fun handleCallWithMessage(ctx: Context, raw: String, t: String, ui: AssistantUi) {
        val msg = extractAfterSay(raw)
            ?: raw.substringAfter("بلغه").substringAfter("بلغهم").trim().ifBlank { null }
        if (msg.isNullOrBlank()) {
            ui.say("قول: اتصل بفلان وقوله وبعدها الرسالة اللي عايزني أقولها له.")
            return
        }
        // أسماء المخاطبين: بين اتصل/كلم وكلمة وقول/وبلغ
        var namesPart = t
        for (m in listOf(" وقوله", " وقولهم", " وقول له", " وقول", " وبلغهم", " وبلغه")) {
            val i = namesPart.indexOf(m)
            if (i >= 0) { namesPart = namesPart.substring(0, i); break }
        }
        namesPart = namesPart.removePrefix("اتصل").removePrefix("كلم").trim()
        namesPart = namesPart.removePrefix("ب").trim()
        // فصل مخاطب أو اتنين: "احمد ومحمد" / "احمد و محمد"
        val rawNames = namesPart.split(Regex("\\s+و\\s+|\\s+و(?=\\S)"))
            .map { it.trim().removePrefix("ب").trim() }.filter { it.length >= 2 }
            .take(2)
        if (rawNames.isEmpty()) { ui.say("اتصل بمين؟ قول اسم الشخص من جهات الاتصال."); return }
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_CONTACTS)
            != PackageManager.PERMISSION_GRANTED
        ) { ui.say("محتاج إذن جهات الاتصال الأول من زرار الأذونات."); return }
        val hits = mutableListOf<ContactHit>()
        for (n in rawNames) {
            val hit = findContact(ctx, n)
            if (hit == null) { ui.say("مش لاقي «$n» في جهات الاتصال."); return }
            hits.add(hit)
        }
        val who = hits.joinToString(" وبعدين ") { it.name }
        val spoken = "أهلًا، أنا NOBODY AI، بكلمك بالنيابة عن بشمهندس إسلام أحمد. هو بيطلب منك: $msg"
        ui.confirm(
            "مكالمة بالنيابة",
            "هتصل بـ $who، ولما يرد تدوس «الطرف رد، شغّل الرسالة» فأقول بصوتي على السبيكر:\n«$spoken»\n\nبصراحة: أندرويد بيمنع حقن صوتي جوه المكالمة مباشرة، فالصوت بيطلع على السبيكر والمايك بيلقطه. خلي التليفون قريب ومتكتمش المايك."
        ) {
            PendingCallHolder.current = PendingCall(hits, spoken)
            ui.say("جهزت المكالمة بالنيابة. دوس «اتصال الآن» من الكارت اللي ظهر، ولما يرد دوس «الطرف رد، شغّل الرسالة».")
        }
    }

    fun dialPending(ctx: Context, ui: AssistantUi) {
        val pc = PendingCallHolder.current ?: return
        val hit = pc.contacts.getOrNull(pc.index) ?: return
        val canCall = ContextCompat.checkSelfPermission(ctx, Manifest.permission.CALL_PHONE) ==
            PackageManager.PERMISSION_GRANTED
        val intent = if (canCall) Intent(Intent.ACTION_CALL, Uri.parse("tel:${hit.number}"))
        else Intent(Intent.ACTION_DIAL, Uri.parse("tel:${hit.number}"))
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            ctx.startActivity(intent)
            pc.called = true
            PendingCallHolder.current = pc.copy()
            ui.say(
                if (canCall) "بتصل بـ ${hit.name}. أول ما يرد، ارجع للتطبيق ودوس «الطرف رد، شغّل الرسالة»."
                else "فتحت رقم ${hit.name}، دوس اتصال، ولما يرد ارجع ودوس «الطرف رد، شغّل الرسالة»."
            )
        } catch (e: Exception) { ui.say("مش قادر أتصل: ${e.message}") }
    }

    private fun handleCall(ctx: Context, raw: String, t: String, ui: AssistantUi) {
        var name = t.removePrefix("اتصل").removePrefix("كلم").removePrefix("رن علي").removePrefix("رن على").trim()
        name = name.removePrefix("ب").removePrefix("على ").removePrefix("علي ").trim()
        // رقم مباشر
        val digits = name.filter { it.isDigit() || it == '+' }
        val hit: ContactHit? = when {
            digits.length >= 7 && name.replace(digits, "").trim().length <= 2 -> ContactHit(digits, digits)
            name.isBlank() -> null
            else -> findContact(ctx, name)
        }
        if (hit == null) {
            if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
                ui.say("محتاج إذن جهات الاتصال الأول من زرار الأذونات في التطبيق.")
            } else ui.say("مش لاقي «$name» في جهات الاتصال.")
            return
        }
        ui.confirm("تأكيد مكالمة", "أتصل بـ ${hit.name} (${hit.number})؟") {
            val canCall = ContextCompat.checkSelfPermission(ctx, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
            val intent = if (canCall) {
                Intent(Intent.ACTION_CALL, Uri.parse("tel:${hit.number}"))
            } else {
                Intent(Intent.ACTION_DIAL, Uri.parse("tel:${hit.number}"))
            }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                ctx.startActivity(intent)
                ui.say(if (canCall) "بتصل بـ ${hit.name}." else "فتحت الرقم في التليفون، دوس اتصال. ولو عايزني أتصل مباشرة اديني إذن المكالمات.")
            } catch (e: Exception) { ui.say("مش قادر أعمل المكالمة: ${e.message}") }
        }
    }

    private fun handleSend(ctx: Context, raw: String, t: String, ui: AssistantUi) {
        val msg = extractAfterSay(raw)
        val isWhats = t.contains("واتساب") || t.contains("whatsapp")
        val isSms = t.contains("رساله") || t.contains("sms") || t.contains("اس ام اس")
        // الاسم: بعد "ل" وقبل "قول"
        var namePart = t
        val sayIdx = listOf(" قول ", " قوله ", " اكتب ").map { t.indexOf(it) }.filter { it >= 0 }.minOrNull()
        if (sayIdx != null) namePart = t.substring(0, sayIdx)
        namePart = namePart.removePrefix("ابعت").removePrefix("ابعث").removePrefix("ارسل").trim()
        namePart = namePart.replace("واتساب", "").replace("whatsapp", "").replace("رساله", "").replace("sms", "").trim()
        namePart = namePart.removePrefix("ل").removePrefix("الى ").removePrefix("إلى ").trim()
        namePart = namePart.removePrefix("علي ").removePrefix("على ").trim()
        if (msg.isNullOrBlank()) { ui.say("قول الرسالة بعد كلمة «قول». مثال: ابعت واتساب لأحمد قول أنا جاي."); return }
        if (namePart.isBlank()) { ui.say("ابعت لمين؟ قول اسم الشخص."); return }
        val hit = findContact(ctx, namePart)
        if (hit == null) {
            if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
                ui.say("محتاج إذن جهات الاتصال الأول من زرار الأذونات.")
            } else ui.say("مش لاقي «$namePart» في جهات الاتصال.")
            return
        }
        if (isWhats || !isSms) {
            ui.confirm("تأكيد إرسال واتساب", "أبعت واتساب لـ ${hit.name}:\n$msg\n\nهيفتح واتساب على المحادثة والرسالة جاهزة، وانت تدوس إرسال هناك (واتساب بيمنع الإرسال التلقائي الكامل من بره).") {
                ui.say(sendWhatsApp(ctx, hit, msg))
            }
        } else {
            ui.confirm("تأكيد إرسال رسالة SMS", "أبعت SMS لـ ${hit.name} (${hit.number}):\n$msg") {
                ui.say(sendSms(ctx, hit, msg))
            }
        }
    }

    private fun sendWhatsApp(ctx: Context, hit: ContactHit, msg: String): String {
        val pm = ctx.packageManager
        val pkg = listOf("com.whatsapp", "com.whatsapp.w4b").firstOrNull { pm.getLaunchIntentForPackage(it) != null }
            ?: return "واتساب مش مثبت على التليفون."
        var num = hit.number.filter { it.isDigit() || it == '+' }
        num = when {
            num.startsWith("+") -> num.drop(1)
            num.startsWith("00") -> num.drop(2)
            num.startsWith("01") && num.length == 11 -> "20" + num.drop(1)
            num.startsWith("1") && num.length == 10 -> "20$num"
            else -> num
        }
        val url = "https://wa.me/$num?text=" + Uri.encode(msg)
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage(pkg)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            ctx.startActivity(intent)
            "فتحت محادثة ${hit.name} في واتساب والرسالة جاهزة، دوس إرسال."
        } catch (e: Exception) { "مش قادر أفتح واتساب: ${e.message}" }
    }

    private fun sendSms(ctx: Context, hit: ContactHit, msg: String): String {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${hit.number}"))
                .putExtra("sms_body", msg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return try {
                ctx.startActivity(intent)
                "فتحت الرسالة جاهزة في تطبيق الرسايل، دوس إرسال. ولو اديتني إذن SMS أبعتها مباشرة."
            } catch (e: Exception) { "مش قادر أفتح تطبيق الرسايل." }
        }
        return try {
            val sm: SmsManager = if (Build.VERSION.SDK_INT >= 31) {
                ctx.getSystemService(SmsManager::class.java)
            } else {
                @Suppress("DEPRECATION") SmsManager.getDefault()
            }
            val parts = sm.divideMessage(msg)
            sm.sendMultipartTextMessage(hit.number, null, parts, null, null)
            "بعت الرسالة لـ ${hit.name}."
        } catch (e: Exception) { "فشل إرسال الرسالة: ${e.message}" }
    }

    fun extractAfterSay(raw: String): String? {
        val markers = listOf(" قول ", " قوله ", " اكتب ", " قل ")
        var bestIdx = -1; var bestLen = 0
        for (m in markers) {
            val i = raw.indexOf(m)
            if (i >= 0 && (bestIdx == -1 || i < bestIdx)) { bestIdx = i; bestLen = m.length }
        }
        if (bestIdx == -1) return null
        return raw.substring(bestIdx + bestLen).trim().trim('"').ifBlank { null }
    }

    private val numWords = mapOf(
        "واحده" to 1, "واحد" to 1, "اتنين" to 2, "اثنين" to 2, "تلاته" to 3, "ثلاثه" to 3,
        "اربعه" to 4, "خمسه" to 5, "سته" to 6, "سبعه" to 7, "ثمانيه" to 8, "تمانيه" to 8,
        "تسعه" to 9, "عشره" to 10, "حداشر" to 11, "اتناشر" to 12, "عشرين" to 20,
        "تلاتين" to 30, "اربعين" to 40, "خمسين" to 50, "ستين" to 60
    )

    fun extractNumber(t: String): Int? {
        Regex("\\d+").find(t)?.let { return it.value.toIntOrNull() }
        for ((w, v) in numWords) if (t.contains(w)) return v
        return null
    }
}
