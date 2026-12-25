package com.eslam.nobodyai

import android.accessibilityservice.AccessibilityService
import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.speech.tts.TextToSpeech
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.Locale

data class NotifItem(
    val key: String,
    val pkg: String,
    val appLabel: String,
    val title: String,
    val text: String,
    val time: Long,
    val contentIntent: PendingIntent?,
    val replyAction: Notification.Action?
)

object NotificationStore {
    private val items = mutableListOf<NotifItem>()
    @Volatile var listenerConnected = false

    @Synchronized
    fun add(item: NotifItem) {
        items.removeAll { it.key == item.key }
        items.add(0, item)
        while (items.size > 30) items.removeAt(items.lastIndex)
    }

    @Synchronized
    fun remove(key: String) { items.removeAll { it.key == key } }

    @Synchronized
    fun all(): List<NotifItem> = items.toList()

    @Synchronized
    fun lastReplyable(): NotifItem? = items.firstOrNull { it.replyAction != null }

    fun summary(): String {
        val list = all()
        if (list.isEmpty()) {
            return if (listenerConnected) "مفيش إشعارات جديدة دلوقتي."
            else "قراءة الإشعارات مش مفعّلة. فعّلها من زرار «تفعيل قراءة الإشعارات» في التطبيق واختار NOBODY AI."
        }
        val sb = StringBuilder("عندك ${list.size} إشعار. ")
        list.take(5).forEachIndexed { i, n ->
            sb.append("${i + 1}) من ${n.appLabel}: ${n.title}، ${n.text}. ")
        }
        return sb.toString()
    }

    fun openLast(ctx: Context): String {
        val last = all().firstOrNull() ?: return "مفيش إشعار أفتحه."
        val pi = last.contentIntent ?: return "الإشعار ده مفيهوش محادثة تتفتح."
        return try {
            pi.send()
            "فتحت محادثة ${last.appLabel}."
        } catch (e: Exception) { "مش قادر أفتح المحادثة: ${e.message}" }
    }

    fun reply(ctx: Context, item: NotifItem, msg: String): String {
        val action = item.replyAction ?: return "الإشعار ده مفيهوش رد سريع."
        val inputs = action.remoteInputs ?: return "الإشعار ده مفيهوش خانة رد."
        return try {
            val intent = Intent()
            val bundle = Bundle()
            for (ri in inputs) bundle.putCharSequence(ri.resultKey, msg)
            RemoteInput.addResultsToIntent(inputs, intent, bundle)
            action.actionIntent.send(ctx, 0, intent)
            "بعت الرد على ${item.appLabel}."
        } catch (e: Exception) { "فشل الرد: ${e.message}" }
    }

    fun isEnabled(ctx: Context): Boolean {
        val flat = Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners") ?: return false
        val cn = ComponentName(ctx, NobodyNotificationService::class.java)
        return flat.split(":").any { ComponentName.unflattenFromString(it) == cn }
    }
}

class NobodyNotificationService : NotificationListenerService() {
    private var tts: TextToSpeech? = null

    override fun onListenerConnected() {
        NotificationStore.listenerConnected = true
        try {
            activeNotifications?.forEach { handle(it, speak = false) }
        } catch (_: Exception) {}
    }

    override fun onListenerDisconnected() { NotificationStore.listenerConnected = false }

    override fun onNotificationPosted(sbn: StatusBarNotification) { handle(sbn, speak = true) }
    override fun onNotificationRemoved(sbn: StatusBarNotification) { NotificationStore.remove(sbn.key) }

    private fun handle(sbn: StatusBarNotification, speak: Boolean) {
        if (sbn.packageName == packageName) return
        val n = sbn.notification ?: return
        val extras = n.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: ""
        var text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: ""
        if (text.isBlank()) text = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString() ?: ""
        if (title.isBlank() && text.isBlank()) return
        val appLabel = try {
            val pm = packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(sbn.packageName, 0)).toString()
        } catch (e: Exception) { sbn.packageName }
        val replyAction = n.actions?.firstOrNull { a -> !a.remoteInputs.isNullOrEmpty() }
        val item = NotifItem(sbn.key, sbn.packageName, appLabel, title, text, sbn.postTime, n.contentIntent, replyAction)
        NotificationStore.add(item)
        if (speak && Prefs.speakNotifs(this) && text.isNotBlank()) {
            speakText("إشعار من $appLabel: $title، $text")
        }
    }

    private fun speakText(text: String) {
        if (tts == null) {
            tts = TextToSpeech(this) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    tts?.language = Locale("ar", "EG")
                    tts?.speak(text, TextToSpeech.QUEUE_ADD, null, "notif")
                }
            }
        } else {
            tts?.speak(text, TextToSpeech.QUEUE_ADD, null, "notif")
        }
    }
}

class NobodyAccessibilityService : AccessibilityService() {
    companion object {
        @Volatile var instance: NobodyAccessibilityService? = null
        fun isEnabled(ctx: Context): Boolean {
            val flat = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
            val cn = ComponentName(ctx, NobodyAccessibilityService::class.java)
            return flat.split(":").any { ComponentName.unflattenFromString(it) == cn }
        }
    }

    override fun onServiceConnected() { instance = this }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}
    override fun onDestroy() { if (instance === this) instance = null; super.onDestroy() }

    fun goBack() = performGlobalAction(GLOBAL_ACTION_BACK)
    fun goHome() = performGlobalAction(GLOBAL_ACTION_HOME)
    fun goRecents() = performGlobalAction(GLOBAL_ACTION_RECENTS)
    fun openShade() = performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
    fun screenshot(): Boolean =
        if (Build.VERSION.SDK_INT >= 28) performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT) else false
    fun lock(): Boolean =
        if (Build.VERSION.SDK_INT >= 28) performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN) else false

    fun clickText(target: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val norm = normalizeAr(target)
        val found = findNode(root) { node ->
            val txt = node.text?.toString() ?: node.contentDescription?.toString() ?: ""
            txt.isNotBlank() && (normalizeAr(txt) == norm || normalizeAr(txt).contains(norm))
        } ?: return false
        var node: AccessibilityNodeInfo? = found
        while (node != null) {
            if (node.isClickable) return node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            node = node.parent
        }
        return found.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    fun typeText(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        val editable = focused ?: findNode(root) { it.isEditable && it.isVisibleToUser }
        ?: return false
        val args = Bundle()
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        return editable.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    fun scroll(down: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        val scrollable = findNode(root) { it.isScrollable } ?: return false
        return scrollable.performAction(
            if (down) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        )
    }

    private fun findNode(root: AccessibilityNodeInfo, pred: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (pred(root)) return root
        for (i in 0 until root.childCount) {
            val child = root.getChild(i) ?: continue
            val r = findNode(child, pred)
            if (r != null) return r
        }
        return null
    }
}
