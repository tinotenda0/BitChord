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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Where Plex stands, for the hero and the shelves. */
sealed interface PlexUi {
    data object NotLinked : PlexUi
    /** Showing [code] for the user to enter at plex.tv/link. */
    data class Linking(val code: String?, val failed: String? = null) : PlexUi
    data class Linked(
        val server: PlexServer,
        val upNext: List<PlexItem> = emptyList(),
        val recentlyAdded: List<PlexItem> = emptyList(),
        /** What the hero shows off; see [PlexApi.featured]. */
        val featured: List<PlexItem> = emptyList(),
    ) : PlexUi
}

/** Where the hero's picks come from. */
enum class HeroSource { Plex, IPlayer }

/** The TV's home: what HOME opens, and where every app returns to. */
class HomeActivity : ComponentActivity() {
    private var apps by mutableStateOf<List<TvApp>>(emptyList())
    private var favourites by mutableStateOf<List<String>>(emptyList())
    /** Bumped each time HOME is pressed while already home, to send focus back to the top. */
    private var homePresses by mutableIntStateOf(0)
    private var plex by mutableStateOf<PlexUi>(PlexUi.NotLinked)
    /** The hero's source as chosen in the menu; null until someone chooses. */
    private var chosenHeroSource by mutableStateOf<HeroSource?>(null)
    private var iplayer by mutableStateOf<List<IPlayerItem>>(emptyList())
    private lateinit var store: Favourites
    private lateinit var account: PlexAccount
    private lateinit var plexApi: PlexApi
    private lateinit var nowPlaying: NowPlaying
    private var linking: Job? = null

    /** Apps installed, removed, updated or disabled: the shelves follow. */
    private val packageChanges = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = reload()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Favourites(this)
        account = PlexAccount(this)
        plexApi = PlexApi(account.clientId)
        nowPlaying = NowPlaying(this)
        account.server()?.let { plex = PlexUi.Linked(it) }
        chosenHeroSource = store.heroSource()
        // Home has nowhere to go back to.
        onBackPressedDispatcher.addCallback(this) { }

        setContent {
            val playing by nowPlaying.state.collectAsState()
            HomeScreen(
                apps = apps,
                favourites = favourites,
                homePresses = homePresses,
                plex = plex,
                heroSource = heroSource(),
                iplayer = iplayer,
                nowPlaying = playing,
                actions = HomeActions(
                    launch = { app -> start(app.launch) },
                    favouritesChanged = { next ->
                        favourites = next
                        store.write(next)
                    },
                    appInfo = { app ->
                        start(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", app.packageName, null)))
                    },
                    settings = { start(Intent(Settings.ACTION_SETTINGS)) },
                    openPlexItem = { item ->
                        (plex as? PlexUi.Linked)?.let { linked ->
                            if (!start(linked.server.open(item))) launchPackage(PLEX_PACKAGE)
                        }
                    },
                    connectPlex = ::startLinking,
                    cancelLinking = ::cancelLinking,
                    disconnectPlex = {
                        account.forget()
                        plex = PlexUi.NotLinked
                    },
                    togglePlayback = { info ->
                        val controls = info.controller.transportControls
                        if (info.playing) controls.pause() else controls.play()
                    },
                    openNowPlaying = { info -> launchPackage(info.packageName) },
                    openIPlayer = {
                        IPLAYER_PACKAGES.firstOrNull { pkg -> apps.any { it.packageName == pkg } }?.let(::launchPackage)
                    },
                    heroSourceChanged = { source ->
                        chosenHeroSource = source
                        store.setHeroSource(source)
                        lifecycleScope.launch { refreshIPlayer() }
                    },
                ),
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

        // Plex is re-read whenever home comes back into view — returning from
        // Plex itself moves an episode along — and every few minutes while it stays.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    refreshPlex()
                    refreshIPlayer()
                    delay(5 * 60_000L)
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        nowPlaying.start()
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

    private suspend fun refreshPlex() {
        val linked = plex as? PlexUi.Linked ?: return
        val upNext = runCatching { plexApi.upNext(linked.server) }
        val recent = runCatching { plexApi.recentlyAdded(linked.server) }
        // Picked once per visit, so the hero doesn't reshuffle under someone mid-read.
        val featured = if (linked.featured.isEmpty()) runCatching { plexApi.featured(linked.server) } else null
        // A failed read keeps what was already on screen rather than emptying the shelves.
        val current = plex as? PlexUi.Linked ?: return
        plex = current.copy(
            upNext = upNext.getOrDefault(current.upNext),
            recentlyAdded = recent.getOrDefault(current.recentlyAdded),
            featured = featured?.getOrNull() ?: current.featured,
        )
    }

    /**
     * What the menu chose; until then, Plex on a TV signed in to it and iPlayer
     * on one that isn't — so a TV without Plex still has something to feature.
     */
    private fun heroSource(): HeroSource =
        chosenHeroSource ?: if (plex is PlexUi.Linked) HeroSource.Plex else HeroSource.IPlayer

    /** iPlayer's picks, read once per visit to home and only while the hero shows them. */
    private suspend fun refreshIPlayer() {
        if (heroSource() != HeroSource.IPlayer || iplayer.isNotEmpty()) return
        iplayer = runCatching { IPlayer.popular() }.getOrDefault(emptyList())
    }

    override fun onStop() {
        nowPlaying.stop()
        // Fresh picks next time home comes back into view.
        iplayer = emptyList()
        super.onStop()
    }

    private fun startLinking() {
        linking?.cancel()
        plex = PlexUi.Linking(code = null)
        linking = lifecycleScope.launch {
            try {
                val pin = plexApi.requestPin()
                plex = PlexUi.Linking(pin.code)
                // Plex keeps a code alive for about fifteen minutes.
                repeat(450) {
                    delay(2_000)
                    val token = plexApi.checkPin(pin) ?: return@repeat
                    val server = plexApi.findServer(token)
                    if (server == null) {
                        val who = plexApi.accountName(token)?.let { " as $it" }.orEmpty()
                        plex = PlexUi.Linking(pin.code, failed = "Signed in$who. ${plexApi.lastFailure ?: "No Plex server answered from this TV."}")
                        return@launch
                    }
                    account.save(server)
                    plex = PlexUi.Linked(server)
                    refreshPlex()
                    return@launch
                }
                plex = PlexUi.Linking(null, failed = "The code expired. Try again.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                plex = PlexUi.Linking(null, failed = "Couldn't reach Plex. Check the TV's connection and try again.")
            }
        }
    }

    private fun cancelLinking() {
        linking?.cancel()
        linking = null
        plex = account.server()?.let { PlexUi.Linked(it) } ?: PlexUi.NotLinked
    }

    /** Opens something the user chose; the stock home it may pass through (Fire OS's Appstore) is left alone. */
    private fun start(intent: Intent): Boolean {
        HomeOverride.hold()
        return runCatching { startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
    }

    private fun launchPackage(packageName: String) {
        val intent = packageManager.getLeanbackLaunchIntentForPackage(packageName)
            ?: packageManager.getLaunchIntentForPackage(packageName)
            ?: return
        start(intent)
    }
}

/** Everything the home screen can ask the activity to do. */
class HomeActions(
    val launch: (TvApp) -> Unit,
    val favouritesChanged: (List<String>) -> Unit,
    val appInfo: (TvApp) -> Unit,
    val settings: () -> Unit,
    val openPlexItem: (PlexItem) -> Unit,
    val connectPlex: () -> Unit,
    val cancelLinking: () -> Unit,
    val disconnectPlex: () -> Unit,
    val togglePlayback: (NowPlayingInfo) -> Unit,
    val openNowPlaying: (NowPlayingInfo) -> Unit,
    val openIPlayer: () -> Unit,
    val heroSourceChanged: (HeroSource) -> Unit,
)
