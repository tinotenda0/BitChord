package com.music.bitchord.launcher

import android.text.format.DateFormat
import androidx.compose.animation.AnimatedContent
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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay

private const val GRID_COLUMNS = 5

@Composable
fun HomeScreen(
    apps: List<TvApp>,
    favourites: List<String>,
    homePresses: Int,
    onLaunch: (TvApp) -> Unit,
    onFavouritesChange: (List<String>) -> Unit,
    onAppInfo: (TvApp) -> Unit,
    onSettings: () -> Unit,
) {
    val byPackage = remember(apps) { apps.associateBy { it.packageName } }
    val favouriteApps = remember(byPackage, favourites) { favourites.mapNotNull { byPackage[it] } }
    val otherApps = remember(apps, favourites) { apps.filter { it.packageName !in favourites } }

    var focusedApp by remember { mutableStateOf<TvApp?>(null) }
    var menuFor by remember { mutableStateOf<TvApp?>(null) }
    val listState = rememberLazyListState()
    val favouritesEntry = remember { FocusRequester() }

    // The canvas picks up the focused app's colour, as the TV app's does from artwork.
    val tint by animateColorAsState(
        targetValue = focusedApp?.tint ?: Glass.CanvasTop,
        animationSpec = tween(600),
        label = "canvasTint",
    )

    // Focus starts on the first favourite once the apps have loaded, and goes back
    // there whenever HOME is pressed on the home screen itself.
    val hasFavourites = favouriteApps.isNotEmpty()
    LaunchedEffect(hasFavourites, homePresses) {
        if (!hasFavourites) return@LaunchedEffect
        listState.animateScrollToItem(0)
        runCatching { favouritesEntry.requestFocus() }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(Glass.CanvasTop, Glass.CanvasBottom)))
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
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(top = Dimens.SafeMarginVertical, bottom = 56.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            item(key = "header") {
                Header(focusedApp = focusedApp, onSettings = onSettings)
            }
            if (hasFavourites) {
                item(key = "favourites") {
                    TvRow(
                        items = favouriteApps,
                        key = { it.packageName },
                        entry = favouritesEntry,
                    ) { _, app ->
                        AppCard(
                            app = app,
                            modifier = Modifier.width(200.dp),
                            onFocused = { focusedApp = app },
                            onClick = { onLaunch(app) },
                            onLongClick = { menuFor = app },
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
                                onClick = { onLaunch(app) },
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
                onFavouritesChange = onFavouritesChange,
                onAppInfo = {
                    menuFor = null
                    onAppInfo(app)
                },
                onDismiss = { menuFor = null },
            )
        }
    }
}

/** The clock, the date, Settings, and the focused app's name above the shelves. */
@Composable
private fun Header(focusedApp: TvApp?, onSettings: () -> Unit) {
    val context = LocalContext.current
    val now = rememberMinute()
    val time = DateFormat.format(if (DateFormat.is24HourFormat(context)) "HH:mm" else "h:mm", now).toString()
    val date = DateFormat.format("EEEE d MMMM", now).toString()

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Dimens.SafeMarginHorizontal),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = time, style = Type.Clock, color = Glass.TextPrimary)
                Text(text = date, style = Type.Callout, color = Glass.TextSecondary)
            }
            RoundButton(onClick = onSettings)
        }
        Spacer(Modifier.height(40.dp))
        AnimatedContent(
            targetState = focusedApp?.label.orEmpty(),
            transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(160)) },
            label = "focusedLabel",
            modifier = Modifier.padding(horizontal = Dimens.SafeMarginHorizontal),
        ) { label ->
            Text(
                text = label,
                style = Type.LargeTitle,
                color = Glass.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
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

@Composable
private fun RoundButton(onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(36.dp)
            .tvLift(interaction, CircleShape, focusedScale = 1.12f, elevation = 8.dp)
            .tvPlatter(interaction, resting = Glass.Fill)
            .tvClick(interaction, onClick = onClick),
    ) {
        Icon(
            imageVector = Icons.Rounded.Settings,
            contentDescription = "Settings",
            tint = if (focused) Glass.OnPlatter else Glass.TextPrimary.copy(alpha = 0.8f),
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun ShelfTitle(title: String) {
    Text(
        text = title,
        style = Type.Headline,
        color = Glass.TextPrimary.copy(alpha = 0.88f),
        modifier = Modifier.padding(start = Dimens.SafeMarginHorizontal, top = 18.dp, bottom = 2.dp),
    )
}

/**
 * An app as a tvOS lockup: its banner lifts on focus and its name steps down out
 * of the way below. Apps without a banner get their icon on a tinted plate.
 */
@Composable
private fun AppCard(
    app: TvApp,
    onFocused: () -> Unit,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(10.dp)
    val captionDrop by animateDpAsState(if (focused) 7.dp else 0.dp, LiftDpSpring, label = "captionDrop")

    Column(modifier = modifier) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .onFocusChanged { if (it.isFocused) onFocused() }
                .tvLift(interaction, shape)
                .tvClick(interaction, onLongClick = onLongClick, onClick = onClick)
                .background(Glass.Placeholder),
        ) {
            if (app.banner != null) {
                Image(
                    bitmap = app.banner,
                    contentDescription = app.label,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.linearGradient(
                                listOf(app.tint.copy(alpha = 0.55f), app.tint.copy(alpha = 0.18f)),
                            ),
                        ),
                )
                Image(
                    bitmap = app.icon,
                    contentDescription = app.label,
                    modifier = Modifier.fillMaxSize(0.46f),
                )
            }
        }
        Text(
            text = app.label,
            style = Type.CardTitle,
            color = if (focused) Glass.TextPrimary else Glass.TextPrimary.copy(alpha = 0.7f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .graphicsLayer { translationY = captionDrop.toPx() }
                .padding(top = 8.dp),
        )
    }
}

/** Long-press on an app: favourite it, reorder the Favourites shelf, or open its info. */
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

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier
                .width(320.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(Color(0xFF1E1E23))
                .padding(14.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(start = 6.dp, bottom = 10.dp, top = 2.dp),
            ) {
                Image(bitmap = app.icon, contentDescription = null, modifier = Modifier.size(28.dp))
                Spacer(Modifier.width(12.dp))
                Text(app.label, style = Type.Headline, color = Glass.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (index < 0) {
                MenuRow("Add to Favourites", first = true) {
                    onFavouritesChange(favourites + app.packageName)
                    onDismiss()
                }
            } else {
                if (index > 0) MenuRow("Move left", first = true) { move(-1) }
                if (index < favourites.lastIndex) MenuRow("Move right", first = index == 0) { move(+1) }
                MenuRow("Remove from Favourites", first = favourites.size == 1) {
                    onFavouritesChange(favourites - app.packageName)
                    onDismiss()
                }
            }
            MenuRow("App info", onClick = onAppInfo)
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
