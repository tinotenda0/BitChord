package com.music.bitchord.launcher

import android.text.format.DateFormat
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay

private const val GRID_COLUMNS = 5
private val HeroHeight = 292.dp
private val Canvas = Color(0xFF0E0E11)

/** What the hero shows: a pick from Plex or iPlayer, already resolved to what's drawn and what OK does. */
private class Featured(
    val key: String,
    /** "Featured on marble", "Popular on BBC iPlayer". */
    val label: String,
    val title: String,
    val subtitle: String,
    val summary: String,
    val backdrop: String?,
    /** The hero button's label. */
    val action: String,
    val open: () -> Unit,
)

@Composable
fun HomeScreen(
    apps: List<TvApp>,
    favourites: List<String>,
    homePresses: Int,
    plex: PlexUi,
    heroSource: HeroSource,
    iplayer: List<IPlayerItem>,
    nowPlaying: NowPlayingInfo?,
    actions: HomeActions,
) {
    val byPackage = remember(apps) { apps.associateBy { it.packageName } }
    val favouriteApps = remember(byPackage, favourites) { favourites.mapNotNull { byPackage[it] } }
    val otherApps = remember(apps, favourites) { apps.filter { it.packageName !in favourites } }

    val linked = plex as? PlexUi.Linked
    val server = linked?.server
    val upNext = linked?.upNext.orEmpty()
    val recent = linked?.recentlyAdded.orEmpty()
    val serverName = server?.name?.ifBlank { null } ?: "Plex"
    val newLabel = "New on $serverName"

    // The hero shows off what's on the server, or what's popular on iPlayer —
    // not what's mid-watch, which has its own row — moving on every few seconds.
    val plexPicks = linked?.featured.orEmpty()
    val showcase = remember(heroSource, plexPicks, iplayer, server) {
        when (heroSource) {
            HeroSource.IPlayer -> iplayer.map { item ->
                Featured(
                    key = "iplayer:" + item.id,
                    label = "Popular on BBC iPlayer",
                    title = item.title,
                    subtitle = item.subtitle,
                    summary = item.summary,
                    backdrop = item.image,
                    action = "Open iPlayer",
                    open = actions.openIPlayer,
                )
            }
            HeroSource.Plex -> plexPicks.map { item ->
                Featured(
                    key = "plex:" + item.ratingKey,
                    label = "Featured on $serverName",
                    title = item.title,
                    subtitle = item.subtitle,
                    summary = item.summary,
                    backdrop = server?.image(item.backdrop, 1280, 720),
                    action = "Open in Plex",
                    open = { actions.openPlexItem(item) },
                )
            }
        }
    }
    var heroIndex by remember(showcase) { mutableIntStateOf(0) }
    var heroFocused by remember { mutableStateOf(false) }
    // Moves on by itself only while nobody is on the hero; a manual step, or
    // leaving the hero, starts the wait over.
    LaunchedEffect(showcase, heroFocused, heroIndex) {
        if (heroFocused || showcase.size < 2) return@LaunchedEffect
        delay(9_000)
        heroIndex = (heroIndex + 1) % showcase.size
    }
    fun step(by: Int) {
        if (showcase.isNotEmpty()) heroIndex = (heroIndex + by + showcase.size) % showcase.size
    }
    val shown = showcase.getOrNull(heroIndex)

    var focusedApp by remember { mutableStateOf<TvApp?>(null) }
    var menuFor by remember { mutableStateOf<TvApp?>(null) }
    var homeMenu by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val upNextEntry = remember { FocusRequester() }
    val appsEntry = remember { FocusRequester() }

    // On the hero, the whole top of the page belongs on screen — clock, picture and all —
    // not just as much as the focused button needs.
    LaunchedEffect(heroFocused) {
        if (heroFocused) listState.animateScrollToItem(0)
    }

    // Focus starts on the first thing worth pressing — the episode you were
    // watching, or else your first app — and goes back there on HOME.
    val hasUpNext = upNext.isNotEmpty()
    val hasFavourites = favouriteApps.isNotEmpty()
    LaunchedEffect(homePresses, hasUpNext, hasFavourites) {
        if (!hasUpNext && !hasFavourites) return@LaunchedEffect
        // The row may not be laid out yet the moment its data arrives; a requester
        // that isn't attached throws, so try again for a few frames.
        val target = if (hasUpNext) upNextEntry else appsEntry
        for (attempt in 0 until 10) {
            if (runCatching { target.requestFocus() }.isSuccess) break
            delay(50)
        }
        // After the focus, not before: focusing a row nudges the page to it, and
        // the first rows always fit under the hero, so home rests at the very top.
        delay(80)
        listState.animateScrollToItem(0)
    }

    // The backdrop belongs to the top of the page; it fades as the page scrolls on.
    val scrolledAway by remember {
        derivedStateOf {
            if (listState.firstVisibleItemIndex > 0) 1f
            else (listState.firstVisibleItemScrollOffset / 500f).coerceIn(0f, 1f)
        }
    }
    val backdrop = shown?.backdrop
    // Without a backdrop the canvas still picks up colour, from the focused app.
    val tint by animateColorAsState(
        targetValue = if (backdrop == null) focusedApp?.tint ?: Glass.CanvasTop else Color.Transparent,
        animationSpec = tween(600),
        label = "canvasTint",
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Canvas)
            .drawBehind {
                drawRect(
                    Brush.radialGradient(
                        colors = listOf(tint.copy(alpha = 0.30f), Color.Transparent),
                        center = Offset(size.width * 0.22f, -size.height * 0.1f),
                        radius = size.width * 0.85f,
                    ),
                )
            },
    ) {
        Backdrop(
            url = backdrop,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .fillMaxWidth(0.82f)
                .fillMaxHeight(0.78f)
                .graphicsLayer { alpha = 1f - scrolledAway },
        )

        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(bottom = 56.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            item(key = "hero") {
                Hero(
                    shown = shown,
                    position = heroIndex to showcase.size,
                    plex = plex,
                    heroSource = heroSource,
                    nowPlaying = nowPlaying,
                    actions = actions,
                    onHomeMenu = { homeMenu = true },
                    browse = HeroBrowse(
                        focused = heroFocused,
                        onFocusChanged = { heroFocused = it },
                        previous = { step(-1) },
                        next = { step(+1) },
                    ),
                )
            }
            if (hasUpNext && server != null) {
                item(key = "upNext") {
                    ShelfTitle("Continue watching")
                    TvRow(items = upNext, key = { it.ratingKey }, entry = upNextEntry) { _, item ->
                        MediaCard(
                            item = item,
                            imageUrl = server.image(item.still, 400, 225),
                            onClick = { actions.openPlexItem(item) },
                        )
                    }
                }
            }
            if (hasFavourites) {
                item(key = "apps") {
                    ShelfTitle("Apps")
                    TvRow(items = favouriteApps, key = { it.packageName }, entry = appsEntry) { _, app ->
                        AppCard(
                            app = app,
                            modifier = Modifier.width(152.dp),
                            onFocused = { focusedApp = app },
                            onClick = { actions.launch(app) },
                            onLongClick = { menuFor = app },
                        )
                    }
                }
            }
            if (recent.isNotEmpty() && server != null) {
                item(key = "recent") {
                    ShelfTitle(newLabel)
                    TvRow(items = recent, key = { "new:" + it.ratingKey }) { _, item ->
                        PosterCard(
                            item = item,
                            imageUrl = server.image(item.poster, 236, 354),
                            onClick = { actions.openPlexItem(item) },
                        )
                    }
                }
            }
            if (otherApps.isNotEmpty()) {
                item(key = "allTitle") {
                    ShelfTitle(if (hasFavourites) "All apps" else "Apps")
                }
                items(otherApps.chunked(GRID_COLUMNS), key = { row -> "row:" + row.first().packageName }) { row ->
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(Dimens.CardSpacing),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Dimens.SafeMarginHorizontal, vertical = 10.dp),
                    ) {
                        row.forEach { app ->
                            AppCard(
                                app = app,
                                modifier = Modifier.weight(1f),
                                onFocused = { focusedApp = app },
                                onClick = { actions.launch(app) },
                                onLongClick = { menuFor = app },
                            )
                        }
                        // A short last row keeps the columns of the rows above it.
                        repeat(GRID_COLUMNS - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }

        menuFor?.let { app ->
            AppMenu(
                app = app,
                favourites = favourites,
                onFavouritesChange = actions.favouritesChanged,
                onAppInfo = {
                    menuFor = null
                    actions.appInfo(app)
                },
                onDismiss = { menuFor = null },
            )
        }
        if (homeMenu) {
            HomeMenu(
                plex = plex,
                heroSource = heroSource,
                onHeroSource = { homeMenu = false; actions.heroSourceChanged(it) },
                onSettings = { homeMenu = false; actions.settings() },
                onConnect = { homeMenu = false; actions.connectPlex() },
                onDisconnect = { homeMenu = false; actions.disconnectPlex() },
                onDismiss = { homeMenu = false },
            )
        }
        (plex as? PlexUi.Linking)?.let { linking ->
            PlexLinkDialog(linking, onRetry = actions.connectPlex, onCancel = actions.cancelLinking)
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Top of the page
// ─────────────────────────────────────────────────────────────────────────────

/** Full-bleed artwork behind the hero, dissolving into the canvas on its left and bottom edges. */
@Composable
private fun Backdrop(url: String?, modifier: Modifier) {
    if (url == null) return
    Box(
        modifier = modifier
            // The picture itself fades to nothing (DstIn keeps only as much of it
            // as the mask allows), rather than a dark gradient being laid over its
            // edges: an overlay ends in a seam where its colour meets the canvas,
            // and a linear ramp shows a hard line where it stops. Eased ramps
            // leave no edge to see.
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                drawRect(BackdropMaskHorizontal, blendMode = BlendMode.DstIn)
                drawRect(BackdropMaskVertical, blendMode = BlendMode.DstIn)
            },
    ) {
        Crossfade(targetState = url, animationSpec = tween(500), label = "backdrop") { current ->
            AsyncImage(
                model = current,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        // A light veil across the top, so the clock and the pill stay legible on a bright picture.
        Box(
            Modifier
                .fillMaxSize()
                .background(Brush.verticalGradient(*eased(from = 0f, to = 0.22f, startAlpha = 0.45f, endAlpha = 0f, color = Color.Black))),
        )
    }
}

/** Smoothstep colour stops between two points of a gradient, so the ramp has no visible start or end. */
private fun eased(from: Float, to: Float, startAlpha: Float, endAlpha: Float, color: Color = Color.Black): Array<Pair<Float, Color>> =
    Array(9) { i ->
        val t = i / 8f
        val s = t * t * (3 - 2 * t)
        (from + (to - from) * t) to color.copy(alpha = startAlpha + (endAlpha - startAlpha) * s)
    }

/** Opaque from the right, gone by the left third: the hero's text sits on canvas, not picture. */
private val BackdropMaskHorizontal = Brush.horizontalGradient(*eased(from = 0.02f, to = 0.62f, startAlpha = 0f, endAlpha = 1f))

/** Full strength through the middle, easing out well before the bottom edge. */
private val BackdropMaskVertical = Brush.verticalGradient(*eased(from = 0.45f, to = 1f, startAlpha = 1f, endAlpha = 0f))

@Composable
private fun Hero(
    shown: Featured?,
    position: Pair<Int, Int>,
    plex: PlexUi,
    heroSource: HeroSource,
    nowPlaying: NowPlayingInfo?,
    actions: HomeActions,
    onHomeMenu: () -> Unit,
    browse: HeroBrowse,
) {
    val context = LocalContext.current
    val now = rememberMinute()
    val time = DateFormat.format(if (DateFormat.is24HourFormat(context)) "HH:mm" else "h:mm", now).toString()
    val date = DateFormat.format("EEEE d MMMM", now).toString()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(HeroHeight)
            .padding(start = Dimens.SafeMarginHorizontal, end = Dimens.SafeMarginHorizontal, top = Dimens.SafeMarginVertical),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            // With something to feature the clock steps back to the corner; on its own it is the hero.
            if (shown != null) {
                Text(time, style = Type.Headline, color = Glass.TextPrimary)
                Spacer(Modifier.width(10.dp))
                Text(date, style = Type.Callout, color = Glass.TextSecondary)
            }
            Spacer(Modifier.weight(1f))
            if (nowPlaying != null) {
                NowPlayingPill(nowPlaying, onClick = { actions.togglePlayback(nowPlaying) }, onLongClick = { actions.openNowPlaying(nowPlaying) })
                Spacer(Modifier.width(10.dp))
            }
            RoundButton(onClick = onHomeMenu)
        }
        Spacer(Modifier.weight(1f))
        if (shown != null) {
            HeroText(shown)
            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                PillButton(
                    label = shown.action,
                    onClick = shown.open,
                    modifier = Modifier
                        .onFocusChanged { browse.onFocusChanged(it.isFocused) }
                        // While the hero has focus, left and right page through the
                        // featured picks instead of leaving it.
                        .onPreviewKeyEvent { event ->
                            if (event.type != KeyEventType.KeyDown || position.second < 2) return@onPreviewKeyEvent false
                            when (event.key) {
                                Key.DirectionLeft -> { browse.previous(); true }
                                Key.DirectionRight -> { browse.next(); true }
                                else -> false
                            }
                        },
                )
                if (position.second > 1) {
                    Spacer(Modifier.width(18.dp))
                    PageDots(index = position.first, count = position.second, showArrows = browse.focused)
                }
            }
        } else {
            Text(time, style = Type.Clock.copy(fontSize = 64.sp, lineHeight = 68.sp, letterSpacing = (-1.2).sp), color = Glass.TextPrimary)
            Text(date, style = Type.Headline.copy(fontWeight = FontWeight.W500), color = Glass.TextSecondary)
            if (plex is PlexUi.NotLinked && heroSource == HeroSource.Plex) {
                Spacer(Modifier.height(18.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PillButton("Connect Plex", onClick = actions.connectPlex)
                    Spacer(Modifier.width(14.dp))
                    Text("See what you're watching on Marble, right here", style = Type.Callout, color = Glass.TextSecondary)
                }
            }
        }
        Spacer(Modifier.height(10.dp))
    }
}

@Composable
private fun HeroText(shown: Featured) {
    AnimatedContent(
        targetState = shown,
        contentKey = { it.key },
        // Out, then in: two titles of different lengths crossfading on top of
        // each other read as one garbled block.
        transitionSpec = { fadeIn(tween(320, delayMillis = 220)) togetherWith fadeOut(tween(200)) },
        label = "hero",
    ) { featured ->
        val item = featured
        Column(modifier = Modifier.widthIn(max = 460.dp)) {
            Text(featured.label, style = Type.Callout, color = Glass.TextSecondary)
            Text(
                text = item.title,
                style = Type.LargeTitle.copy(fontSize = 36.sp, lineHeight = 42.sp, letterSpacing = (-0.6).sp),
                color = Glass.TextPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (item.subtitle.isNotBlank()) {
                Text(item.subtitle, style = Type.Body, color = Glass.TextPrimary.copy(alpha = 0.78f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (item.summary.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(item.summary, style = Type.Callout, color = Glass.TextSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** What the hero needs to be browsed by hand. */
private class HeroBrowse(
    val focused: Boolean,
    val onFocusChanged: (Boolean) -> Unit,
    val previous: () -> Unit,
    val next: () -> Unit,
)

/**
 * Which of the featured picks is showing: a short bar for this one, dots for
 * the rest, and — while the hero has focus — arrows saying left and right page.
 */
@Composable
private fun PageDots(index: Int, count: Int, showArrows: Boolean) {
    val arrows by animateFloatAsState(if (showArrows) 1f else 0f, tween(200), label = "arrows")
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(
            Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
            contentDescription = null,
            tint = Glass.TextPrimary,
            modifier = Modifier.size(18.dp).graphicsLayer { alpha = arrows },
        )
        repeat(count) { i ->
            val width by animateDpAsState(if (i == index) 18.dp else 6.dp, LiftDpSpring, label = "dot")
            Box(
                Modifier
                    .size(width = width, height = 6.dp)
                    .clip(CircleShape)
                    .background(if (i == index) Glass.TextPrimary else Glass.TextTertiary),
            )
        }
        Icon(
            Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint = Glass.TextPrimary,
            modifier = Modifier.size(18.dp).graphicsLayer { alpha = arrows },
        )
    }
}

/** The wall-clock time, updated on the minute. */
@Composable
private fun rememberMinute(): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(60_000 - now % 60_000)
        }
    }
    return now
}

/** What's playing anywhere on the TV. OK plays or pauses it; holding OK opens the app playing it. */
@Composable
private fun NowPlayingPill(info: NowPlayingInfo, onClick: () -> Unit, onLongClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val ink = if (focused) Glass.OnPlatter else Glass.TextPrimary
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .height(40.dp)
            .tvLift(interaction, CircleShape, focusedScale = 1.06f, elevation = 8.dp)
            .tvPlatter(interaction, resting = Glass.Fill)
            .tvClick(interaction, onLongClick = onLongClick, onClick = onClick)
            .padding(start = 5.dp, end = 14.dp),
    ) {
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(CircleShape)
                .background(Glass.Placeholder),
        ) {
            when {
                info.art != null -> Image(info.art, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                info.artUri != null -> AsyncImage(info.artUri, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
        }
        Spacer(Modifier.width(9.dp))
        Column(modifier = Modifier.widthIn(max = 200.dp)) {
            Text(info.title, style = Type.CardTitle, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (info.artist.isNotBlank()) {
                Text(info.artist, style = Type.Caption, color = ink.copy(alpha = 0.62f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.width(10.dp))
        if (info.playing) PauseGlyph(ink) else Icon(Icons.Rounded.PlayArrow, "Play", tint = ink, modifier = Modifier.size(18.dp))
    }
}

/** Two bars; the core icon set has no pause. */
@Composable
private fun PauseGlyph(color: Color) {
    Row(horizontalArrangement = Arrangement.spacedBy(3.dp), modifier = Modifier.size(18.dp).padding(horizontal = 4.dp, vertical = 3.dp)) {
        Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(1.dp)).background(color))
        Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(1.dp)).background(color))
    }
}

@Composable
private fun RoundButton(onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(40.dp)
            .tvLift(interaction, CircleShape, focusedScale = 1.1f, elevation = 8.dp)
            .tvPlatter(interaction, resting = Glass.Fill)
            .tvClick(interaction, onClick = onClick),
    ) {
        Icon(
            imageVector = Icons.Rounded.Settings,
            contentDescription = "Settings",
            tint = if (focused) Glass.OnPlatter else Glass.TextPrimary.copy(alpha = 0.8f),
            modifier = Modifier.size(19.dp),
        )
    }
}

@Composable
private fun PillButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .height(38.dp)
            .tvLift(interaction, CircleShape, focusedScale = 1.06f, elevation = 8.dp)
            .tvPlatter(interaction, resting = Glass.Fill.copy(alpha = 0.18f))
            .tvClick(interaction, onClick = onClick)
            .padding(horizontal = 20.dp),
    ) {
        Text(label, style = Type.Body.copy(fontWeight = FontWeight.W600), color = if (focused) Glass.OnPlatter else Glass.TextPrimary)
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Shelves
// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun ShelfTitle(title: String) {
    Text(
        text = title,
        style = Type.Headline,
        color = Glass.TextPrimary.copy(alpha = 0.88f),
        modifier = Modifier.padding(start = Dimens.SafeMarginHorizontal, top = 14.dp),
    )
}

@Composable
private fun ProgressBar(progress: Float, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .height(4.dp)
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.25f)),
    ) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(progress).clip(CircleShape).background(Color.White))
    }
}

/** The tvOS lockup: artwork that lifts on focus, its caption stepping down out of the way. */
@Composable
private fun Lockup(
    width: Dp,
    aspectRatio: Float,
    title: String,
    subtitle: String?,
    onClick: () -> Unit,
    onFocused: () -> Unit = {},
    onLongClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    artwork: @Composable BoxScope.() -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val captionDrop by animateDpAsState(if (focused) 7.dp else 0.dp, LiftDpSpring, label = "captionDrop")
    Column(modifier = modifier.then(if (width != Dp.Unspecified) Modifier.width(width) else Modifier)) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(aspectRatio)
                .onFocusChanged { if (it.isFocused) onFocused() }
                .tvLift(interaction, RoundedCornerShape(10.dp))
                .tvClick(interaction, onLongClick = onLongClick, onClick = onClick)
                .background(Glass.Placeholder),
            content = artwork,
        )
        Column(modifier = Modifier.graphicsLayer { translationY = captionDrop.toPx() }.padding(top = 8.dp)) {
            Text(
                text = title,
                style = Type.CardTitle,
                color = if (focused) Glass.TextPrimary else Glass.TextPrimary.copy(alpha = 0.72f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, style = Type.Caption, color = Glass.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** An episode or film in Continue watching: its still, how far through, and what it is. */
@Composable
private fun MediaCard(item: PlexItem, imageUrl: String?, onClick: () -> Unit) {
    Lockup(
        width = 200.dp,
        aspectRatio = 16f / 9f,
        title = item.title,
        subtitle = item.subtitle,
        onClick = onClick,
    ) {
        AsyncImage(imageUrl, item.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        if (item.progress != null) {
            ProgressBar(
                item.progress,
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
            )
        }
    }
}

/** A poster in Recently added. */
@Composable
private fun PosterCard(item: PlexItem, imageUrl: String?, onClick: () -> Unit) {
    Lockup(
        width = 118.dp,
        aspectRatio = 2f / 3f,
        title = item.title,
        subtitle = item.subtitle,
        onClick = onClick,
    ) {
        AsyncImage(imageUrl, item.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
    }
}

/** An app: its TV banner, or its icon on a plate of its own colour when it has none. */
@Composable
private fun AppCard(
    app: TvApp,
    onFocused: () -> Unit,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Lockup(
        width = Dp.Unspecified,
        aspectRatio = 16f / 9f,
        title = app.label,
        subtitle = null,
        onFocused = onFocused,
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = modifier,
    ) {
        if (app.banner != null) {
            Image(app.banner, app.label, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            // No banner: a full plate of the app's own colours, its icon large and rounded on it.
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Brush.linearGradient(listOf(app.plate.top, app.plate.bottom))),
            )
            val glyph = app.plate.glyph
            if (glyph != null) {
                Icon(glyph, app.label, tint = Color.White, modifier = Modifier.fillMaxHeight(0.46f).aspectRatio(1f))
            } else {
                Image(
                    app.icon,
                    app.label,
                    modifier = Modifier
                        .fillMaxHeight(0.58f)
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(22)),
                )
            }
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Dialogs
// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun Sheet(onDismiss: () -> Unit, width: Dp = 320.dp, content: @Composable () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier
                .width(width)
                .clip(RoundedCornerShape(18.dp))
                .background(Color(0xFF1E1E23))
                .padding(14.dp),
        ) { content() }
    }
}

/** Long-press on an app: favourite it, reorder Apps, or open its info. */
@Composable
private fun AppMenu(
    app: TvApp,
    favourites: List<String>,
    onFavouritesChange: (List<String>) -> Unit,
    onAppInfo: () -> Unit,
    onDismiss: () -> Unit,
) {
    val index = favourites.indexOf(app.packageName)
    fun move(by: Int) {
        val next = favourites.toMutableList()
        next.add(index + by, next.removeAt(index))
        onFavouritesChange(next)
    }

    Sheet(onDismiss) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 6.dp, bottom = 10.dp, top = 2.dp),
        ) {
            Image(bitmap = app.icon, contentDescription = null, modifier = Modifier.size(28.dp))
            Spacer(Modifier.width(12.dp))
            Text(app.label, style = Type.Headline, color = Glass.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (index < 0) {
            MenuRow("Add to Apps", first = true) {
                onFavouritesChange(favourites + app.packageName)
                onDismiss()
            }
        } else {
            if (index > 0) MenuRow("Move left", first = true) { move(-1) }
            if (index < favourites.lastIndex) MenuRow("Move right", first = index == 0) { move(+1) }
            MenuRow("Remove from Apps", first = favourites.size == 1) {
                onFavouritesChange(favourites - app.packageName)
                onDismiss()
            }
        }
        MenuRow("App info", onClick = onAppInfo)
    }
}

/** The settings button: the TV's own settings, where the hero's picks come from, and Plex. */
@Composable
private fun HomeMenu(
    plex: PlexUi,
    heroSource: HeroSource,
    onHeroSource: (HeroSource) -> Unit,
    onSettings: () -> Unit,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onDismiss: () -> Unit,
) {
    Sheet(onDismiss) {
        Text("Marble Home", style = Type.Headline, color = Glass.TextPrimary, modifier = Modifier.padding(start = 6.dp, bottom = 10.dp, top = 2.dp))
        MenuRow("TV settings", first = true, onClick = onSettings)
        when (heroSource) {
            HeroSource.Plex -> MenuRow("Feature BBC iPlayer instead of Plex") { onHeroSource(HeroSource.IPlayer) }
            HeroSource.IPlayer -> MenuRow("Feature Plex instead of BBC iPlayer") { onHeroSource(HeroSource.Plex) }
        }
        if (plex is PlexUi.Linked) {
            val name = plex.server.name.ifBlank { "Plex" }
            MenuRow("Disconnect $name", onClick = onDisconnect)
        } else {
            MenuRow("Connect Plex", onClick = onConnect)
        }
    }
}

/** Plex's device link: a code to type at plex.tv/link, while the TV waits for the sign-in. */
@Composable
private fun PlexLinkDialog(linking: PlexUi.Linking, onRetry: () -> Unit, onCancel: () -> Unit) {
    Sheet(onDismiss = onCancel, width = 440.dp) {
        Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
            Text("Connect Plex", style = Type.Title, color = Glass.TextPrimary)
            Spacer(Modifier.height(6.dp))
            Text(
                "On your phone or computer, go to plex.tv/link and enter this code.",
                style = Type.Callout,
                color = Glass.TextSecondary,
            )
            Spacer(Modifier.height(16.dp))
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(92.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Glass.Fill),
            ) {
                when {
                    linking.code != null -> Text(
                        linking.code,
                        style = Type.Clock.copy(fontSize = 46.sp, letterSpacing = 12.sp),
                        color = Glass.TextPrimary,
                    )
                    linking.failed == null -> Text("Getting a code…", style = Type.Body, color = Glass.TextSecondary)
                    else -> Text("No code", style = Type.Body, color = Glass.TextTertiary)
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                linking.failed ?: "Waiting for you to sign in… Press Back to cancel.",
                style = Type.Caption,
                color = if (linking.failed != null) Color(0xFFFF8A80) else Glass.TextSecondary,
            )
            Spacer(Modifier.height(12.dp))
        }
        // No Cancel button while waiting: a dialog's first button takes focus,
        // and one stray press of OK would throw the code away. Back cancels.
        if (linking.failed != null) {
            MenuRow("Try again", first = true, onClick = onRetry)
            MenuRow("Cancel", onClick = onCancel)
        }
    }
}

/** The tvOS list row: a quiet capsule that turns into the white platter on focus. */
@Composable
private fun MenuRow(label: String, first: Boolean = false, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    Box(
        contentAlignment = Alignment.CenterStart,
        modifier = Modifier
            .fillMaxWidth()
            .height(40.dp)
            .then(if (first) Modifier.tvInitialFocus() else Modifier)
            .tvLift(interaction, RoundedCornerShape(10.dp), focusedScale = 1.03f, elevation = 6.dp)
            .tvPlatter(interaction, resting = Glass.Fill)
            .tvClick(interaction, onClick = onClick)
            .padding(horizontal = 14.dp),
    ) {
        Text(label, style = Type.Body, color = if (focused) Glass.OnPlatter else Glass.TextPrimary)
    }
}
