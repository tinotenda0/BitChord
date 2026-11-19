package com.music.bitchord.launcher

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * For TVs that won't let their own home screen go. Fire OS refuses to disable
 * Amazon's launcher ("Cannot disable a protected package") and sends HOME to it
 * whatever the preferred home is, so instead this notices the stock home page
 * in front — after HOME, after an app exits, after a reboot — and puts Marble
 * Home over it.
 *
 * Fire OS makes "the stock home page is in front" mean less than it sounds:
 *  - Settings opens by starting Amazon's home page first and the settings
 *    screen a moment later, so a takeover waits [SETTLE_MS] and stands down if
 *    anything else has come to the front since.
 *  - The Appstore *is* Amazon's home page, showing its Appstore tabs. So the
 *    page is looked at, not just its activity name: with Appstore tabs on it, it
 *    is left alone; when it changes back to its own home tabs — Back or HOME
 *    from the store, which change no window — Marble Home takes over.
 *  - Before the page has drawn its tabs it can't be told apart, so when Marble
 *    Home has just opened something ([hold]) the first look is skipped.
 *
 * Remote buttons can't be watched instead: Fire OS hands an accessibility
 * service no key events, from adb or from the remote. Enabled once over adb;
 * see the launcher's notes.
 */
class HomeOverride : AccessibilityService() {
    private val main = Handler(Looper.getMainLooper())
    /** Bumped by every window change, so a pending takeover can tell it has been overtaken. */
    private var latest = 0
    private var stockHomeInFront = false
    private var lookPending = false

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        val pkg = event.packageName?.toString()
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                val seen = ++latest
                val home = STOCK_HOMES[pkg]
                stockHomeInFront = home != null && event.className?.toString()?.let(home::matches) == true
                if (stockHomeInFront) takeOverSoon(seen)
            }
            // The stock home page redrawing in place: the store closing, or HOME
            // pressed on it. Looked at once it settles, not on every frame.
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ->
                if (stockHomeInFront && pkg in STOCK_HOMES && !lookPending) {
                    lookPending = true
                    takeOverSoon(latest)
                }
        }
    }

    private fun takeOverSoon(seen: Int) {
        main.postDelayed({
            lookPending = false
            if (seen == latest && stockHomeInFront && System.currentTimeMillis() >= holdUntil && !showingStore()) {
                startActivity(Intent(this, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }, SETTLE_MS)
    }

    /** Whether the page in front is Fire OS's Appstore, by its tab bar. */
    private fun showingStore(): Boolean {
        val root = runCatching { rootInActiveWindow }.getOrNull() ?: return false
        return root.packageName?.toString() == AMAZON && root.anyNode { it.viewIdResourceName?.startsWith(STORE_TAB) == true }
    }

    private fun AccessibilityNodeInfo.anyNode(test: (AccessibilityNodeInfo) -> Boolean): Boolean {
        if (test(this)) return true
        for (i in 0 until childCount) {
            if (getChild(i)?.anyNode(test) == true) return true
        }
        return false
    }

    override fun onInterrupt() = Unit

    companion object {
        /** Long enough for Fire OS's hop through its home page on the way to Settings. */
        private const val SETTLE_MS = 600L
        /** How long after Marble Home opens something to leave the stock home page alone. */
        private const val HOLD_MS = 4_000L

        private const val AMAZON = "com.amazon.tv.launcher"
        /** The Appstore's tabs on Amazon's page ("nav-tab-apps_for_you_tab", …); its home tabs are movies_and_tv. */
        private const val STORE_TAB = "nav-tab-apps_"

        /** Each stock launcher, and which of its activities is the home page. */
        private val STOCK_HOMES = mapOf(
            AMAZON to Regex(".*\\.HomeActivity.*"),
            "com.google.android.apps.tv.launcherx" to Regex(".*\\.home\\.HomeActivity"),
        )

        @Volatile private var holdUntil = 0L

        /** Called as Marble Home opens an app or a TV screen; see the class notes. */
        fun hold() {
            holdUntil = System.currentTimeMillis() + HOLD_MS
        }
    }
}
