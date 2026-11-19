package com.music.bitchord.launcher

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent

/**
 * For TVs that won't let their own home screen go. Fire OS refuses to disable
 * Amazon's launcher ("Cannot disable a protected package") and sends HOME to it
 * whatever the preferred home is, so instead this notices the stock home page
 * coming to the front — after HOME, after an app exits, after a reboot — and
 * puts Marble Home over it.
 *
 * Only a home page that *stays* in front is replaced. Fire OS opens Settings by
 * starting Amazon's home page first and its settings screen a moment later;
 * taking over on the first of the two locked the TV out of its own Settings.
 * So the takeover waits [SETTLE_MS] and goes ahead only if nothing else has
 * come to the front since. Enabled once over adb; see the launcher's notes.
 */
class HomeOverride : AccessibilityService() {
    private val main = Handler(Looper.getMainLooper())
    /** Bumped by every window change, so a pending takeover can tell it has been overtaken. */
    private var latest = 0

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val seen = ++latest
        val home = STOCK_HOMES[event.packageName?.toString()] ?: return
        if (event.className?.toString()?.let(home::matches) != true) return
        main.postDelayed({
            if (seen == latest) {
                startActivity(Intent(this, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }, SETTLE_MS)
    }

    override fun onInterrupt() = Unit

    private companion object {
        /** Long enough for Fire OS's hop through its home page on the way to Settings. */
        const val SETTLE_MS = 600L

        /** Each stock launcher, and which of its activities is the home page. */
        val STOCK_HOMES = mapOf(
            "com.amazon.tv.launcher" to Regex(".*\\.HomeActivity.*"),
            "com.google.android.apps.tv.launcherx" to Regex(".*\\.home\\.HomeActivity"),
        )
    }
}
