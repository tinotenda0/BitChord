package com.music.bitchord.launcher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The TV's home: what HOME opens, and where every app returns to. */
class HomeActivity : ComponentActivity() {
    private var apps by mutableStateOf<List<TvApp>>(emptyList())
    private var favourites by mutableStateOf<List<String>>(emptyList())
    /** Bumped each time HOME is pressed while already home, to send focus back to the top. */
    private var homePresses by mutableIntStateOf(0)
    private lateinit var store: Favourites

    /** Apps installed, removed, updated or disabled: the shelves follow. */
    private val packageChanges = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = reload()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Favourites(this)
        // Home has nowhere to go back to.
        onBackPressedDispatcher.addCallback(this) { }

        setContent {
            HomeScreen(
                apps = apps,
                favourites = favourites,
                homePresses = homePresses,
                onLaunch = { app -> runCatching { startActivity(app.launch) } },
                onFavouritesChange = { next ->
                    favourites = next
                    store.write(next)
                },
                onAppInfo = { app ->
                    runCatching {
                        startActivity(
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", app.packageName, null))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }
                },
                onSettings = {
                    runCatching { startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                },
            )
        }

        ContextCompat.registerReceiver(
            this,
            packageChanges,
            IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED)
                addAction(Intent.ACTION_PACKAGE_REMOVED)
                addAction(Intent.ACTION_PACKAGE_CHANGED)
                addDataScheme("package")
            },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        reload()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        homePresses++
    }

    override fun onDestroy() {
        unregisterReceiver(packageChanges)
        super.onDestroy()
    }

    private fun reload() {
        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.Default) { loadApps(this@HomeActivity) }
            apps = loaded
            favourites = store.read(loaded)
        }
    }
}
