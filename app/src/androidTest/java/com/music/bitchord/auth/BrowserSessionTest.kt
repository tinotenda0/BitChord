package com.music.bitchord.auth

import android.webkit.CookieManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Runs against the device's real WebView: which cookies it lets go of is the whole question. */
@RunWith(AndroidJUnit4::class)
class BrowserSessionTest {

    @Test
    fun clearingForgetsEveryKindOfGoogleCookie() {
        val manager = CookieManager.getInstance()
        val google = "https://accounts.google.com"
        val music = "https://music.youtube.com"
        val year = "Max-Age=31536000; Path=/"
        manager.setCookie(google, "SID=a; Domain=.google.com; $year")
        manager.setCookie(google, "SAPISID=a; Domain=.google.com; Secure; $year")
        manager.setCookie(google, "__Secure-1PSID=a; Domain=.google.com; Secure; HttpOnly; $year")
        manager.setCookie(google, "__Host-GAPS=a; Secure; HttpOnly; $year")
        manager.setCookie(music, "__Secure-3PAPISID=a; Domain=.youtube.com; Secure; $year")
        manager.setCookie(music, "LOGIN_INFO=a; Domain=.youtube.com; Secure; HttpOnly; $year")
        manager.setCookie("https://discord.com", "keep=a; Secure; $year")
        assertTrue(manager.getCookie(google).contains("__Host-GAPS"))
        assertTrue(manager.getCookie(music).contains("LOGIN_INFO"))

        val cleared = CountDownLatch(1)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            BrowserSession.clearGoogleCookies { cleared.countDown() }
        }

        assertTrue("never reported finishing", cleared.await(20, TimeUnit.SECONDS))
        assertEquals(null, manager.getCookie(google)?.ifBlank { null })
        assertEquals(null, manager.getCookie(music)?.ifBlank { null })
        assertNotNull("other sites' logins stay", manager.getCookie("https://discord.com"))
    }
}
