package com.music.bitchord.launcher

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex

/*
 * The TV app's design kit, the parts a home screen needs: its tokens
 * (tv/.../theme/TvTheme.kt) and its focus primitives (tv/.../components/TvKit.kt).
 * Copied rather than shared — those files sit inside the TV app's sources, which
 * build from the whole phone app — so a change to the look there wants making
 * here too.
 */

val SFProDisplay = FontFamily(
    Font(R.font.sf_pro_display_regular, FontWeight.W400),
    Font(R.font.sf_pro_display_medium, FontWeight.W500),
    Font(R.font.sf_pro_display_semibold, FontWeight.W600),
    Font(R.font.sf_pro_display_bold, FontWeight.W700),
)

object Dimens {
    val SafeMarginHorizontal = 38.dp
    val SafeMarginVertical = 22.dp
    val CardSpacing = 16.dp
}

/** tvOS materials on a dark canvas: white at an alpha, and a white platter on focus. */
object Glass {
    val CanvasTop = Color(0xFF26272C)
    val CanvasBottom = Color(0xFF101012)
    val Fill = Color.White.copy(alpha = 0.10f)
    val Bar = Color.White.copy(alpha = 0.08f)
    val Placeholder = Color(0xFF2E2F33)
    val Platter = Color.White
    val OnPlatter = Color(0xFF0C0C0E)
    val TextPrimary = Color.White
    val TextSecondary = Color.White.copy(alpha = 0.60f)
    val TextTertiary = Color.White.copy(alpha = 0.38f)
}

/** The 10-foot type ramp, in the dp space of a 1080p panel (960 × 540 dp). */
object Type {
    val Clock = TextStyle(fontFamily = SFProDisplay, fontWeight = FontWeight.W600, fontSize = 40.sp, lineHeight = 44.sp, letterSpacing = (-0.6).sp)
    val LargeTitle = TextStyle(fontFamily = SFProDisplay, fontWeight = FontWeight.W700, fontSize = 29.sp, lineHeight = 34.sp, letterSpacing = (-0.3).sp)
    val Title = TextStyle(fontFamily = SFProDisplay, fontWeight = FontWeight.W700, fontSize = 22.sp, lineHeight = 27.sp, letterSpacing = (-0.3).sp)
    val Headline = TextStyle(fontFamily = SFProDisplay, fontWeight = FontWeight.W600, fontSize = 16.sp, lineHeight = 20.sp)
    val Body = TextStyle(fontFamily = SFProDisplay, fontWeight = FontWeight.W500, fontSize = 14.sp, lineHeight = 18.sp)
    val Callout = TextStyle(fontFamily = SFProDisplay, fontWeight = FontWeight.W400, fontSize = 13.sp, lineHeight = 18.sp)
    val CardTitle = TextStyle(fontFamily = SFProDisplay, fontWeight = FontWeight.W500, fontSize = 12.sp, lineHeight = 15.sp)
    val Caption = TextStyle(fontFamily = SFProDisplay, fontWeight = FontWeight.W400, fontSize = 11.sp, lineHeight = 14.sp)
}

private val LiftSpring = spring<Float>(dampingRatio = 0.72f, stiffness = 420f)
val LiftDpSpring = spring<Dp>(dampingRatio = 1f, stiffness = 420f)

/** tvOS focus: the focused element grows towards the viewer and casts a soft shadow; never outlined. */
@Composable
fun Modifier.tvLift(
    interactionSource: MutableInteractionSource,
    shape: Shape,
    focusedScale: Float = 1.08f,
    elevation: Dp = 14.dp,
): Modifier {
    val focused by interactionSource.collectIsFocusedAsState()
    val pressed by interactionSource.collectIsPressedAsState()
    val scale = animateFloatAsState(
        targetValue = when {
            pressed -> 1f + (focusedScale - 1f) * 0.35f
            focused -> focusedScale
            else -> 1f
        },
        animationSpec = LiftSpring,
        label = "tvLiftScale",
    )
    val shadow = animateDpAsState(
        targetValue = if (focused && !pressed) elevation else 0.dp,
        animationSpec = LiftDpSpring,
        label = "tvLiftShadow",
    )
    return this
        .zIndex(if (focused) 1f else 0f)
        .graphicsLayer {
            scaleX = scale.value
            scaleY = scale.value
            shadowElevation = shadow.value.toPx()
            this.shape = shape
            clip = true
            ambientShadowColor = Color.Black
            spotShadowColor = Color.Black
        }
}

/** Click (and optional long-press) with no ripple; on TV this is also the focus target. */
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.tvClick(
    interactionSource: MutableInteractionSource,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
): Modifier = combinedClickable(
    interactionSource = interactionSource,
    indication = null,
    onLongClick = onLongClick,
    onClick = onClick,
)

/** The resting colour behind the content, or the white platter while focused. */
@Composable
fun Modifier.tvPlatter(
    interactionSource: MutableInteractionSource,
    resting: Color,
): Modifier {
    val isFocused by interactionSource.collectIsFocusedAsState()
    val color = animateColorAsState(
        targetValue = if (isFocused) Glass.Platter else resting,
        animationSpec = tween(140),
        label = "tvPlatter",
    )
    return drawBehind { drawRect(color.value) }
}

/** Puts focus here once, when this first enters composition. */
@Composable
fun Modifier.tvInitialFocus(): Modifier {
    val requester = remember { FocusRequester() }
    LaunchedEffect(requester) { runCatching { requester.requestFocus() } }
    return focusRequester(requester)
}

@OptIn(ExperimentalFoundationApi::class)
private object RowNoScrollSpec : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = 0f
}

/**
 * A horizontal row that scrolls by whole cards, so the first card in view always
 * rests on the safe margin; entering it from above or below lands on that card.
 * See TvRow in the TV app for why Compose's own bring-into-view isn't used.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun <T> TvRow(
    items: List<T>,
    key: (T) -> Any,
    modifier: Modifier = Modifier,
    entry: FocusRequester = remember { FocusRequester() },
    spacing: Dp = Dimens.CardSpacing,
    itemContent: @Composable (index: Int, item: T) -> Unit,
) {
    val state = rememberLazyListState()
    var first by remember { mutableIntStateOf(0) }
    var focused by remember { mutableIntStateOf(-1) }
    val density = LocalDensity.current
    val margin = Dimens.SafeMarginHorizontal

    LaunchedEffect(focused) {
        if (focused < 0) return@LaunchedEffect
        val info = state.layoutInfo
        val itemSize = info.visibleItemsInfo.firstOrNull()?.size ?: return@LaunchedEffect
        val (edge, gap) = with(density) { margin.toPx() to spacing.toPx() }
        val slots = ((info.viewportSize.width - 2 * edge + gap) / (itemSize + gap)).toInt().coerceAtLeast(1)
        val next = when {
            focused < first -> focused
            focused > first + slots - 1 -> focused - slots + 1
            else -> first
        }
        if (next != first || state.firstVisibleItemIndex != next || state.firstVisibleItemScrollOffset != 0) {
            first = next
            state.animateScrollToItem(next)
        }
    }

    CompositionLocalProvider(LocalBringIntoViewSpec provides RowNoScrollSpec) {
        LazyRow(
            state = state,
            contentPadding = PaddingValues(start = margin, end = margin, top = 12.dp, bottom = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(spacing),
            modifier = modifier
                .fillMaxWidth()
                .focusProperties {
                    onEnter = { runCatching { entry.requestFocus() } }
                    // Left or right off the end of a row stays put, as on Apple TV,
                    // rather than jumping to whatever happens to lie that way.
                    onExit = {
                        if (requestedFocusDirection == FocusDirection.Left || requestedFocusDirection == FocusDirection.Right) {
                            cancelFocusChange()
                        }
                    }
                }
                .focusGroup(),
        ) {
            itemsIndexed(items = items, key = { _, item -> key(item) }) { index, item ->
                Box(
                    modifier = Modifier
                        .then(if (index == first) Modifier.focusRequester(entry) else Modifier)
                        .onFocusChanged { if (it.hasFocus) focused = index },
                ) {
                    itemContent(index, item)
                }
            }
        }
    }
}
