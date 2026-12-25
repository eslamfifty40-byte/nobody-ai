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
    t = t.replace(Regex("[ً-ٰٟ]"), "")
    t = t.replace('إ', 'ا').replace('أ', 'ا').replace('آ', 'ا')
        .replace('ة', 'ه').replace('ى', 'ي').replace('ؤ', 'و').replace('ئ', 'ي')
    t = t.replace(Regex("[؟?!.,،؛:\"'«»()\\[\\]]"), " ")
    t = t.replace(Regex("\\s+"), " ").trim()
    return t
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

object CommandEngine {

    private val knownApps: Map<String, List<String>> = mapOf(
        "واتساب" to listOf("com.whatsapp", "com.whatsapp.w4b"),
        "whatsapp" to listOf("com.whatsapp", "com.whatsapp.w4b"),
        "فيسبوك" to listOf("com.facebook.katana"),
        "facebook" to listOf("com.facebook.katana"),
        "يوتيوب" to listOf("com.google.android.youtube"),
        "youtube" to listOf("com.google.android.youtube"),
        "تليجرام" to listOf("org.telegram.messenger", "org.telegram.messenger.web"),
        "telegram" to listOf("org.telegram.messenger"),
        "انستجرام" to listOf("com.instagram.android"),
        "انستا" to listOf("com.instagram.android"),
        "تيك توك" to listOf("com.zhiliaoapp.musically"),
        "ماسنجر" to listOf("com.facebook.orca"),
        "جيميل" to listOf("com.google.android.gm"),
        "الايميل" to listOf("com.google.android.gm"),
        "كروم" to listOf("com.android.chrome"),
        "المتصفح" to listOf("com.android.chrome"),
        "الخرايط" to listOf("com.google.android.apps.maps"),
        "الكاميرا" to listOf("com.android.camera2", "com.google.android.GoogleCamera"),
        "المعرض" to listOf("com.google.android.apps.photos"),
        "الصور" to listOf("com.google.android.apps.photos"),
        "الاعدادات" to listOf("com.android.settings"),
        "المنبه" to listOf("com.google.android.deskclock", "com.android.deskclock"),
        "الساعه" to listOf("com.google.android.deskclock", "com.android.deskclock"),
        "الحاسبه" to listOf("com.google.android.calculator", "com.android.calculator2"),
        "جهات الاتصال" to listOf("com.google.android.contacts", "com.android.contacts"),
        "الرسايل" to listOf("com.google.android.apps.messaging", "com.android.mms"),
        "التليفون" to listOf("com.google.android.dialer", "com.android.dialer"),
        "الملفات" to listOf("com.google.android.apps.nbu.files", "com.android.documentsui"),
        "متجر بلاي" to listOf("com.android.vending"),
        "جوجل بلاي" to listOf("com.android.vending"),
        "تويتر" to listOf("com.twitter.android"),
        "اكس" to listOf("com.twitter.android"),
        "سناب شات" to listOf("com.snapchat.android"),
        "سبوتيفاي" to listOf("com.spotify.music")
    )

    fun execute(ctx: Context, rawOriginal: String, ui: AssistantUi) {
        val raw = rawOriginal.trim()
        if (raw.isEmpty()) { ui.say("ماسمعتش أمر. قول تاني."); return }
        val t = normalizeAr(raw)

        // إيقاف الكلام
        if (t in listOf("اسكت", "وقف", "كفايه", "بس", "stop")) { ui.say("حاضر."); return }

        // مساعدة
        if (t.contains("مساعده") || t.contains("بتعمل ايه") || t.contains("اوامر")) {
            ui.say("تقدر تقول: افتح واتساب، اتصل بفلان، اتصل بفلان وقوله كذا وأنا أكلمه بالنيابة على السبيكر بعد ما يرد، ابعت واتساب لفلان قول كذا، اقرا الاشعارات، رد على اخر اشعار قول كذا، علي الصوت، وطي الصوت، شغل الكشاف، الساعه كام، البطاريه كام، ارجع، روح للهوم، دوس على كذا، حط منبه الساعه سبعه الصبح.")
            return
        }

        // وقت / تاريخ / بطارية
        if (t.contains("الساعه كام") || t == "الوقت" || t.contains("كام الساعه")) {
            val f = SimpleDateFormat("h:mm a", Locale("ar", "EG"))
            ui.say("الساعة دلوقتي " + f.format(Date())); return
        }
        if (t.contains("النهارده ايه") || t.contains("التاريخ") || t.contains("يوم ايه")) {
            val f = SimpleDateFormat("EEEE d MMMM yyyy", Locale("ar", "EG"))
            ui.say("النهارده " + f.format(Date())); return
        }
        if (t.contains("البطاريه")) {
            val bm = ctx.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            val lvl = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            ui.say(if (lvl in 0..100) "البطارية $lvl في المية." else "مش قادر أقرأ البطارية دلوقتي.")
            return
        }

        // صوت
        if (t.contains("علي الصوت") || t.contains("زود الصوت") || t.contains("ارفع الصوت")) { volume(ctx, 2); ui.say("عليت الصوت."); return }
        if (t.contains("وطي الصوت") || t.contains("قلل الصوت") || t.contains("نزل الصوت")) { volume(ctx, -2); ui.say("وطيت الصوت."); return }
        if (t.contains("اعلي صوت") || t.contains("اخر الصوت")) { volumeMax(ctx); ui.say("الصوت على الآخر."); return }
        if (t.contains("اكتم") || t.contains("كتم الصوت") || t.contains("صامت")) { volumeMute(ctx); ui.say("كتمت الصوت."); return }

        // كشاف
        if (t.contains("الكشاف") || t.contains("الفلاش")) {
            val on = !(t.contains("اطفي") || t.contains("اقفل") || t.contains("طفي"))
            ui.say(setTorch(ctx, on)); return
        }

        // إشعارات
        if (t.contains("اقرا الاشعارات") || t.contains("الاشعارات") && (t.contains("اقرا") || t.contains("ايه") || t.contains("اخر"))) {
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
        if (t.startsWith("افتح") || t.startsWith("شغل") || t.startsWith("خش علي") || t.startsWith("خش على")) {
            val name = t.removePrefix("افتح").removePrefix("شغل").removePrefix("خش علي").removePrefix("خش على").trim()
                .removePrefix("تطبيق ").trim()
            if (name.isBlank()) { ui.say("افتح إيه؟ قول اسم التطبيق."); return }
            ui.say(openApp(ctx, name)); return
        }

        // كاميرا مباشرة
        if (t.contains("صور") && t.contains("كاميرا")) {
            try {
                ctx.startActivity(Intent(MediaStore.ACTION_IMAGE_CAPTURE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                ui.say("فتحت الكاميرا.")
            } catch (e: Exception) { ui.say("مش قادر أفتح الكاميرا.") }
            return
        }

        ui.say("مش فاهم الأمر ده لسه. قول «مساعدة» وأقولك الأوامر اللي أعرفها.")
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
            val id = cm.cameraIdList.firstOrNull { cid ->
                cm.getCameraCharacteristics(cid).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return "التليفون ده مفيهوش كشاف متاح."
            cm.setTorchMode(id, on)
            if (on) "شغلت الكشاف." else "طفيت الكشاف."
        } catch (e: Exception) { "مش قادر أشغل الكشاف دلوقتي: ${e.message}" }
    }

    fun openApp(ctx: Context, nameNorm: String): String {
        val pm = ctx.packageManager
        // 1) أسماء معروفة
        for ((key, pkgs) in knownApps) {
            if (nameNorm == key || nameNorm.contains(key)) {
                for (pkg in pkgs) {
                    val intent = pm.getLaunchIntentForPackage(pkg)
                    if (intent != null) {
                        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        ctx.startActivity(intent)
                        return "فتحت ${appLabel(ctx, pkg)}."
                    }
                }
                return "تطبيق $nameNorm مش مثبت على التليفون، فمش هفتحه من المتصفح."
            }
        }
        // 2) بحث في التطبيقات المثبتة بالاسم
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(main, 0)
        var best: Pair<String, String>? = null // label, package
        for (ri in apps) {
            val label = ri.loadLabel(pm).toString()
            val ln = normalizeAr(label)
            if (ln == nameNorm) { best = label to ri.activityInfo.packageName; break }
            if (best == null && (ln.contains(nameNorm) || nameNorm.contains(ln)) && ln.length > 2) {
                best = label to ri.activityInfo.packageName
            }
        }
        if (best != null) {
            val intent = pm.getLaunchIntentForPackage(best.second)
            if (intent != null) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ctx.startActivity(intent)
                return "فتحت ${best.first}."
            }
        }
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
