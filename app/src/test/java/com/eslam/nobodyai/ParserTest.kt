package com.eslam.nobodyai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** كل أمر أساسي مسموع لازم يتصنف صح عشان يوصل للتنفيذ. */
class ParserTest {
    @Test fun openWhatsApp() = assertEquals("open_app:واتساب", CommandEngine.classify("افتح واتساب"))
    @Test fun openFacebook() = assertEquals("open_app:فيسبوك", CommandEngine.classify("افتح فيسبوك"))
    @Test fun openFacebookTwoWords() = assertEquals("open_app:فيسبوك", CommandEngine.classify("افتح فيس بوك"))
    @Test fun torchOn() = assertEquals("torch_on", CommandEngine.classify("شغل الكشاف"))
    @Test fun torchOff() = assertEquals("torch_off", CommandEngine.classify("اقفل الكشاف"))
    @Test fun volumeUp() = assertEquals("volume_up", CommandEngine.classify("علي الصوت"))
    @Test fun time() = assertEquals("time", CommandEngine.classify("الساعة كام"))
    @Test fun battery() = assertEquals("battery", CommandEngine.classify("البطارية كام"))
    @Test fun call() = assertEquals("call", CommandEngine.classify("اتصل بأحمد"))
    @Test fun notifications() = assertEquals("notifications", CommandEngine.classify("اقرا الإشعارات"))
    @Test fun scoresPositive() {
        for (cmd in listOf("افتح واتساب", "افتح فيسبوك", "شغل الكشاف", "اقفل الكشاف",
            "علي الصوت", "الساعة كام", "البطارية كام", "اتصل بأحمد", "اقرا الإشعارات")) {
            assertTrue("$cmd score", CommandEngine.score(cmd) > 0)
        }
    }
}
