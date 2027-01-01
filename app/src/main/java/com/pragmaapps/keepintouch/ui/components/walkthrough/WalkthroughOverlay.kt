package com.pragmaapps.keepintouch.ui.components.walkthrough

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.launch
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.pragmaapps.keepintouch.ui.theme.Spacing
import kotlin.math.roundToInt

/** The running tour, for [walkthroughTarget] to report into. Null outside the tour's host. */
val LocalWalkthroughState = compositionLocalOf<WalkthroughState?> { null }

/** Marks this element as something a tour step can highlight. */
fun Modifier.walkthroughTarget(id: String): Modifier = composed {
    val state = LocalWalkthroughState.current
    if (state == null) {
        this
    } else {
        DisposableEffect(state, id) { onDispose { state.targets.remove(id) } }
        onGloballyPositioned { state.targets[id] = it.boundsInWindow() }
    }
}

@Composable
fun WalkthroughHost(state: WalkthroughState, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalWalkthroughState provides state) { content() }
}

private val CardMaxWidth = 420.dp
private val ArrowWidth = 28.dp
private val ArrowHeight = 14.dp
private val CardMargin = Spacing.lg
private val PopupBleed = 10.dp
private val CardGap = 16.dp // highlight padding + breathing room
private val MinHoleHeight = 160.dp // smallest slice of a big target worth showing
private const val MoveMs = 420
private const val ScrimAlpha = 0.74f

/** Same dim the overlay draws, for the schedule sheet's own scrim to match while a sheet step shows. */
val WalkthroughScrimColor: Color = Color.Black.copy(alpha = ScrimAlpha)

/** What one tooltip card shows; also the key AnimatedContent cross-fades between. */
private data class CardModel(val step: WalkthroughStep, val index: Int, val total: Int)

/**
 * Dims everything, cuts a rounded hole around the current step's target, pulses a ring around it,
 * and puts a tooltip card next to it with an arrow pointing at it.
 *
 * Everything moves rather than jumps: the scrim fades in and out, the hole glides from one target
 * to the next, the card slides with it, and card text cross-fades in the direction of travel.
 *
 * Touches are blocked everywhere except - on a step that waits for the user - inside the hole, so
 * they can tap the highlighted thing for real.
 *
 * Draw it once over the app ([inSheet] = false) and once inside the schedule sheet ([inSheet] = true,
 * a separate window the first one can't cover); each only shows the steps that belong to it.
 */
@Composable
fun WalkthroughOverlay(state: WalkthroughState, modifier: Modifier = Modifier.fillMaxSize(), inSheet: Boolean = false) {
    val step = state.current
    val visible = step != null && step.inSheet == inSheet && !step.inDialog
    val model = if (step != null && visible) CardModel(step, state.index, state.steps.size) else null
    // Remembered so the overlay can still draw its last step while it fades out.
    var held by remember { mutableStateOf(model) }
    LaunchedEffect(model) { if (model != null) held = model }
    if (!inSheet) BackHandler(enabled = visible) { if (state.isFirst) state.skip() else state.back() }

    Box(modifier) {
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(tween(300)),
            exit = fadeOut(tween(220))
        ) {
            (model ?: held)?.let { OverlayBody(state, it) }
        }
    }
}

@Composable
private fun OverlayBody(state: WalkthroughState, model: CardModel) {
    val step = model.step
    val density = LocalDensity.current
    var origin by remember { mutableStateOf(Offset.Zero) }
    var size by remember { mutableStateOf(IntSize.Zero) }

    // The live target, in this overlay's own coordinates; null while it isn't on screen yet.
    val target: Rect? = step.targetId?.let { state.targets[it] }?.translate(-origin.x, -origin.y)
        ?.takeIf { size == IntSize.Zero || (it.bottom > 0f && it.top < size.height && it.right > 0f && it.left < size.width) }
    val interactive = (step.waitsFor != null || step.touchThrough) && target != null

    // A step whose target just isn't ready yet keeps the previous spot instead of jumping around.
    var lastTarget by remember { mutableStateOf<Rect?>(null) }
    LaunchedEffect(target) { if (target != null) lastTarget = target }
    val anchor = if (step.targetId == null) null else target ?: lastTarget

    var cardHeight by remember { mutableStateOf(0) }
    val marginPx = with(density) { CardMargin.toPx() }
    // The card is placed against the whole window, not just this overlay: inside the schedule sheet it
    // floats in its own popup, so it can sit above the sheet without the sheet changing size.
    val window = LocalView.current.rootView
    val minY = WindowInsets.statusBars.getTop(density) + marginPx / 2f
    val maxBottom = window.height - WindowInsets.navigationBars.getBottom(density) - marginPx / 2f
    val spot: CardSpot? = anchor?.let {
        placeCard(
            targetTop = it.top + origin.y, targetBottom = it.bottom + origin.y, cardHeight = cardHeight.toFloat(),
            minY = minY, maxBottom = maxBottom,
            gap = with(density) { CardGap.toPx() }, minHole = with(density) { MinHoleHeight.toPx() }
        )
    }
    // What gets highlighted and stays tappable: the target, trimmed if the card needs part of a big one.
    val hole: Rect? = if (anchor != null && spot != null) Rect(anchor.left, spot.holeTop - origin.y, anchor.right, spot.holeBottom - origin.y) else null
    // In window coordinates, unlike [hole].
    val cardTop = spot?.cardTop ?: ((minY + maxBottom - cardHeight) / 2f)
    val cardMaxHeight = spot?.cardMaxHeight ?: (maxBottom - minY)

    // Hole and card glide between steps. The first position either ever gets is snapped to.
    val rectAnim = remember { Animatable(Rect.Zero, Rect.VectorConverter) }
    var placed by remember { mutableStateOf(false) }
    LaunchedEffect(hole) {
        val h = hole ?: return@LaunchedEffect
        if (!placed) { rectAnim.snapTo(h); placed = true }
        else rectAnim.animateTo(h, tween(MoveMs, easing = FastOutSlowInEasing))
    }
    val topAnim = remember { Animatable(0f) }
    var cardPlaced by remember { mutableStateOf(false) }
    LaunchedEffect(cardTop, cardHeight > 0, size) {
        if (cardHeight == 0 || size == IntSize.Zero) return@LaunchedEffect
        if (!cardPlaced) { topAnim.snapTo(cardTop); cardPlaced = true }
        else topAnim.animateTo(cardTop, tween(MoveMs, easing = FastOutSlowInEasing))
    }
    val arrowAlpha by androidx.compose.animation.core.animateFloatAsState(
        if (anchor == null) 0f else 1f, tween(MoveMs, easing = FastOutSlowInEasing), label = "arrowAlpha"
    )
    val holeAlpha by androidx.compose.animation.core.animateFloatAsState(
        if (step.targetId != null && target != null) 1f else 0f, tween(320), label = "holeAlpha"
    )

    Box(
        Modifier
            .fillMaxSize()
            .onGloballyPositioned { origin = it.positionInWindow(); size = it.size }
    ) {
        val pulse = rememberInfiniteTransition(label = "walkthroughPulse")
        val ringGrow by pulse.animateFloat(
            initialValue = 0f, targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(1300, easing = FastOutSlowInEasing), RepeatMode.Restart),
            label = "ring"
        )

        Canvas(Modifier.fillMaxSize().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }) {
            drawRect(Color.Black.copy(alpha = ScrimAlpha))
            val r = rectAnim.value
            if (holeAlpha > 0.01f && placed) {
                val pad = 6.dp.toPx()
                val edge = 3.dp.toPx()
                // Keep the highlight fully on screen even for rows that run edge to edge.
                val left = (r.left - pad).coerceAtLeast(edge)
                val top = (r.top - pad).coerceAtLeast(edge)
                val right = (r.right + pad).coerceAtMost(this.size.width - edge)
                val bottom = (r.bottom + pad).coerceAtMost(this.size.height - edge)
                val corner = CornerRadius(18.dp.toPx())
                drawRoundRect(
                    color = Color.Black.copy(alpha = holeAlpha), topLeft = Offset(left, top),
                    size = Size(right - left, bottom - top), cornerRadius = corner, blendMode = BlendMode.DstOut
                )
                drawRoundRect(
                    color = Color.White.copy(alpha = holeAlpha), topLeft = Offset(left, top),
                    size = Size(right - left, bottom - top), cornerRadius = corner, style = Stroke(width = 2.dp.toPx())
                )
                val grow = ringGrow * 10.dp.toPx()
                drawRoundRect(
                    color = Color.White.copy(alpha = (1f - ringGrow) * 0.7f * holeAlpha),
                    topLeft = Offset(left - grow, top - grow),
                    size = Size(right - left + grow * 2, bottom - top + grow * 2),
                    cornerRadius = CornerRadius(18.dp.toPx() + grow),
                    style = Stroke(width = 3.dp.toPx())
                )
            }
        }

        TouchBlockers(if (target != null) hole else null, interactive)

        val cardWidthPx = minOf(size.width - marginPx.roundToInt() * 2, with(density) { CardMaxWidth.roundToPx() })
            .coerceAtLeast(0)
        val cardLeftPx = (size.width - cardWidthPx) / 2
        val arrowUp = hole == null || cardTop >= hole.top + origin.y

        val card: @Composable (Modifier) -> Unit = { cardModifier ->
            AnimatedContent(
                targetState = model,
                modifier = cardModifier
                    .width(with(density) { cardWidthPx.toDp() })
                    .graphicsLayer { alpha = if (cardPlaced) 1f else 0f },
                transitionSpec = {
                    val forward = targetState.index >= initialState.index
                    val dir = if (forward) 1 else -1
                    (fadeIn(tween(260, delayMillis = 90)) + slideInHorizontally(tween(320, easing = FastOutSlowInEasing)) { it / 10 * dir })
                        .togetherWith(fadeOut(tween(130)) + slideOutHorizontally(tween(260, easing = FastOutSlowInEasing)) { -it / 10 * dir })
                        .using(SizeTransform(clip = false))
                },
                label = "tooltipContent"
            ) { m ->
                val incoming = m.step.id == model.step.id
                // Only scrolls when there is truly no room (very small screen or very large text).
                val capped = incoming && cardHeight > cardMaxHeight
                val scroll = rememberScrollState()
                TooltipCard(
                    state = state, model = m, targetReady = target != null, arrowUp = arrowUp,
                    modifier = (if (capped) {
                        Modifier.heightIn(max = with(density) { cardMaxHeight.coerceAtLeast(0f).toDp() }).verticalScroll(scroll)
                    } else Modifier).onSizeChanged { if (incoming) cardHeight = it.height },
                    arrowX = {
                        val c = if (placed) rectAnim.value.center.x else 0f
                        with(density) {
                            (c + origin.x - cardLeftPx - ArrowWidth.toPx() / 2f)
                                .coerceIn(8.dp.toPx(), (cardWidthPx - ArrowWidth.toPx() - 8.dp.toPx()).coerceAtLeast(8.dp.toPx()))
                        }
                    },
                    arrowAlpha = { arrowAlpha }
                )
            }
        }
        if (step.inSheet) {
            // Room around the card for its shadow and the arrow's bounce, which a window would clip.
            val bleed = with(density) { PopupBleed.roundToPx() }
            val popupX = cardLeftPx - bleed
            val popupY = topAnim.value.roundToInt() - bleed
            val position = remember(popupX, popupY) {
                object : PopupPositionProvider {
                    override fun calculatePosition(
                        anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize
                    ) = IntOffset(popupX, popupY)
                }
            }
            // Not focusable, so Back and typing still go to the sheet underneath.
            Popup(popupPositionProvider = position, properties = PopupProperties(focusable = false, clippingEnabled = false)) {
                card(Modifier.padding(PopupBleed))
            }
        } else {
            card(Modifier.offset { IntOffset(cardLeftPx, (topAnim.value - origin.y).roundToInt()) })
        }
    }
}

/** The tour's card for a step that happens inside a dialog; put it above the dialog's own content. */
@Composable
fun WalkthroughDialogTip(state: WalkthroughState, modifier: Modifier = Modifier) {
    val step = state.current?.takeIf { it.inDialog } ?: return
    TooltipCard(
        state = state, model = CardModel(step, state.index, state.steps.size), targetReady = true,
        arrowUp = false, modifier = modifier, arrowX = { 0f }, arrowAlpha = { 0f }
    )
}

/** Four transparent panels around the hole (or one over everything), so the hole stays tappable. */
@Composable
private fun TouchBlockers(target: Rect?, interactive: Boolean) {
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (!interactive || target == null) {
            Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { } })
            return@BoxWithConstraints
        }
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()
        @Composable
        fun panel(left: Float, top: Float, right: Float, bottom: Float) {
            val l = left.coerceIn(0f, w)
            val t = top.coerceIn(0f, h)
            val pw = (right.coerceIn(0f, w) - l)
            val ph = (bottom.coerceIn(0f, h) - t)
            if (pw <= 0f || ph <= 0f) return
            Box(
                Modifier
                    .offset { IntOffset(l.roundToInt(), t.roundToInt()) }
                    .size(with(density) { pw.toDp() }, with(density) { ph.toDp() })
                    .pointerInput(Unit) { detectTapGestures { } }
            )
        }
        panel(0f, 0f, w, target.top)
        panel(0f, target.bottom, w, h)
        panel(0f, target.top, target.left, target.bottom)
        panel(target.right, target.top, w, target.bottom)
    }
}

@Composable
private fun TooltipCard(
    state: WalkthroughState,
    model: CardModel,
    targetReady: Boolean,
    arrowUp: Boolean,
    modifier: Modifier,
    arrowX: () -> Float,
    arrowAlpha: () -> Float
) {
    val step = model.step
    val container = MaterialTheme.colorScheme.surfaceContainerHigh
    val hasTarget = step.targetId != null
    val bounce by rememberInfiniteTransition(label = "arrowBounce").animateFloat(
        initialValue = 0f, targetValue = 5f,
        animationSpec = infiniteRepeatable(tween(650, easing = LinearEasing), RepeatMode.Reverse),
        label = "bounce"
    )
    val isFirst = model.index == 0
    val isLast = model.index == model.total - 1

    Column(modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        if (hasTarget && arrowUp) Arrow(container, true, arrowX, arrowAlpha, bounce)
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = container),
            elevation = CardDefaults.cardElevation(defaultElevation = 8.dp)
        ) {
            Column(Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.md), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        step.chapter.uppercase(),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    if (isLast) Box(Modifier) else TextButton(
                        onClick = state::skip,
                        modifier = Modifier.heightIn(min = 32.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp)
                    ) { Text("Skip tour") }
                }
                TourProgress(state, (model.index + 1f) / model.total)
                Text(step.title, style = MaterialTheme.typography.titleLarge)
                Text(
                    step.description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (step.waitsFor != null && !targetReady) {
                    Text(
                        "Getting things ready...",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    step.hint?.let {
                        Text(it, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                    }
                }
                // Back always on the left, Next always on the right (each slot stays when empty).
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (isFirst || !step.canGoBack || step.inDialog) Box(Modifier) else TextButton(onClick = state::back) { Text("Back") }
                    if (step.waitsFor == null) {
                        Button(onClick = state::next) {
                            Text(
                                when {
                                    isFirst -> "Start tour"
                                    isLast -> "Done"
                                    else -> "Next"
                                }
                            )
                        }
                    } else {
                        Box(Modifier)
                    }
                }
            }
        }
        if (hasTarget && !arrowUp) Arrow(container, false, arrowX, arrowAlpha, bounce)
    }
}

@Composable
private fun TourProgress(state: WalkthroughState, target: Float) {
    val fill = remember { Animatable(state.shownProgress) }
    LaunchedEffect(target) {
        state.shownProgress = target
        fill.animateTo(target, tween(600, easing = FastOutSlowInEasing))
    }
    LinearProgressIndicator(
        progress = { fill.value },
        modifier = Modifier.fillMaxWidth().height(6.dp),
        gapSize = 0.dp,
        drawStopIndicator = {}
    )
}

/** A triangle in the card's colour, following the highlight horizontally and nudging toward it. */
@Composable
private fun Arrow(color: Color, pointingUp: Boolean, x: () -> Float, alpha: () -> Float, bounce: Float) {
    Canvas(
        Modifier
            .size(ArrowWidth, ArrowHeight)
            .graphicsLayer {
                translationX = x()
                translationY = if (pointingUp) -bounce.dp.toPx() else bounce.dp.toPx()
                this.alpha = alpha()
            }
    ) {
        val path = Path().apply {
            if (pointingUp) {
                moveTo(0f, size.height); lineTo(size.width / 2f, 0f); lineTo(size.width, size.height)
            } else {
                moveTo(0f, 0f); lineTo(size.width / 2f, size.height); lineTo(size.width, 0f)
            }
            close()
        }
        drawPath(path, color)
    }
}

/**
 * The tour's pages, in order - three parts, told as one story: meet the screens, make a schedule
 * yourself, see where it lands. Nothing here navigates for the user: tab and segment changes are
 * steps that wait for the user to tap the highlighted element.
 *
 * [currentRoute] lets "tap this tab" steps skip themselves when you're already there.
 */
fun defaultWalkthroughSteps(
    todayRoute: String,
    peopleRoute: String,
    settingsRoute: String,
    remindersRoute: String,
    currentRoute: () -> String?
): List<WalkthroughStep> {
    val meet = "Part 1 · Look around"
    val make = "Part 2 · Add a person"
    val see = "Part 3 · Check it"
    fun goTo(id: String, route: String, title: String, text: String, chapter: String, label: String) = WalkthroughStep(
        id, title, text, targetId = TARGET_TAB_PREFIX + route, hint = "Tap \"$label\"",
        waitsFor = routeEvent(route), chapter = chapter, skipWhen = { currentRoute() == route }
    )
    return listOf(
        WalkthroughStep(
            "welcome", "Welcome to In Touch!",
            "In Touch helps you remember to call the people you care about. You pick a person and how often " +
                "to call them. The app reminds you. Let's try it together!",
            chapter = meet
        ),
        goTo("go_today", todayRoute, "Start at Today",
            "These buttons at the bottom take you to the 3 main pages.", meet, "Today"),
        WalkthroughStep(
            "today", "Today: who to call",
            "This page shows who you should call today. When you call them, the app ticks their name. " +
                "You can also swipe a name to the right to tick it yourself.",
            targetId = TARGET_TODAY_SUMMARY, chapter = meet
        ),
        goTo("go_people", peopleRoute, "Next: People",
            "This is where you pick who you want to call.", meet, "People"),
        WalkthroughStep(
            "people", "People: two lists",
            "\"Call Schedules\" shows people you already plan to call. \"All contacts\" shows everyone " +
                "saved in your phone.",
            targetId = TARGET_PEOPLE_SEGMENTS, chapter = meet
        ),
        WalkthroughStep(
            "people_all", "Let's add a person",
            "First, open the list of everyone in your phone.",
            targetId = TARGET_PEOPLE_SEGMENTS, hint = "Tap \"All contacts\"", waitsFor = EVENT_SEGMENT_ALL, chapter = make
        ),
        WalkthroughStep(
            STEP_PICK_CONTACT, "Pick a person",
            "Choose someone you like talking to. Slide the list up or down to find them, then tap their name.",
            targetId = TARGET_CONTACT_LIST, hint = "Tap a name", waitsFor = EVENT_SHEET_OPENED,
            touchThrough = true, chapter = make
        ),
        WalkthroughStep(
            "sheet_intro", "Make a call plan",
            "This page plans your calls to the person you picked. The app calls this plan a \"schedule\". " +
                "Let's fill it in, one box at a time.",
            targetId = TARGET_SHEET_TITLE, inSheet = true, chapter = make
        ),
        WalkthroughStep(
            "sheet_recurrence", "Recurrence: how often?",
            "How often do you want to call? Just one time, every day, every week, every 2 weeks or every month. " +
                "Tap the box to choose.",
            targetId = TARGET_SHEET_RECURRENCE, inSheet = true, touchThrough = true, chapter = make
        ),
        WalkthroughStep(
            "sheet_due", "Next due: which day?",
            "This is the day of your next call. Pick today to see it on the Today page right away.",
            targetId = TARGET_SHEET_DUE, inSheet = true, touchThrough = true, chapter = make
        ),
        WalkthroughStep(
            "sheet_time", "Call time: what time?",
            "You can skip this. If you pick a time, the app reminds you 10 minutes early and marks the " +
                "call as Important.",
            targetId = TARGET_SHEET_TIME, inSheet = true, touchThrough = true, chapter = make
        ),
        WalkthroughStep(
            "sheet_notes", "Notes: what to talk about",
            "You can skip this too. Write something to remember, like \"Ask about the new puppy\". " +
                "Only you can see it.",
            targetId = TARGET_SHEET_NOTES, inSheet = true, chapter = make
        ),
        WalkthroughStep(
            "sheet_create", "Save your plan",
            "All done! Now save it.",
            targetId = TARGET_SHEET_CREATE, inSheet = true,
            hint = "Tap \"Create schedule\"", waitsFor = EVENT_SCHEDULE_CREATED, chapter = make
        ),
        WalkthroughStep(
            "people_created", "You did it!",
            "Your person is now in \"Call Schedules\". Tap their name any time to change or delete the plan.",
            targetId = TARGET_CREATED_SCHEDULE, chapter = see
        ),
        goTo("go_today_again", todayRoute, "Go back to Today",
            "Let's look for your new call.", see, "Today"),
        WalkthroughStep(
            "today_created", "Your calls wait here",
            "If you picked today, your new call is here. If you picked another day, it shows up on that day. " +
                "Call by phone or WhatsApp and the app ticks it for you.",
            targetId = TARGET_TODAY_CREATED, chapter = see
        ),
        goTo(STEP_GO_SETTINGS, settingsRoute, "One last page",
            "Settings is where you help the app work well.", see, "Settings"),
        WalkthroughStep(
            STEP_SETTINGS, "Settings: let the app help",
            "The app needs your OK to see when you make a call, so it can tick it for you.",
            targetId = TARGET_PERMISSIONS, chapter = see
        ),
        WalkthroughStep(
            STEP_GO_REMINDERS, "Call reminders",
            "The app can remind you about calls you still need to make. Let's look.",
            targetId = TARGET_REMINDERS_CARD, hint = "Tap \"Call reminders\"",
            waitsFor = routeEvent(remindersRoute), chapter = see
        ),
        WalkthroughStep(
            STEP_REMINDER_DEFAULT, "Your reminder time",
            "The app already has one reminder for you, at 8pm every day. You can change it to any time you like.",
            targetId = TARGET_REMINDER_ROW, chapter = see, canGoBack = false
        ),
        WalkthroughStep(
            STEP_REMINDER_CHANGE, "Try changing it",
            "Open the clock for this reminder.",
            targetId = TARGET_REMINDER_CHANGE, hint = "Tap \"Change\"",
            waitsFor = EVENT_REMINDER_PICKER_OPENED, chapter = see
        ),
        WalkthroughStep(
            STEP_REMINDER_PICK, "Pick your time",
            "Choose the hour and minutes that suit you, then tap OK.",
            waitsFor = EVENT_REMINDER_SAVED, chapter = see, inDialog = true
        ),
        WalkthroughStep(
            STEP_DONE, "You're ready!",
            "Remember: pick a person, choose how often, then call when the app reminds you. To see this again, " +
                "go to Settings and tap \"Replay app tour\".",
            chapter = see, canGoBack = false
        )
    )
}

fun routeEvent(route: String) = "route:$route"

/** Replaces the hands-on part when there's no contact to practise on. */
val NoContactStep = WalkthroughStep(
    "no_contact", "Add a person later",
    "We couldn't find anyone to practise with. Go to Settings and let the app see your contacts. Then tap \"Replay app tour\" to try again."
)

const val STEP_PICK_CONTACT = "pick_contact"
const val STEP_GO_SETTINGS = "go_settings"
const val STEP_SETTINGS = "settings"
const val STEP_GO_REMINDERS = "go_reminders"
const val STEP_REMINDER_DEFAULT = "reminder_default"
const val STEP_REMINDER_CHANGE = "reminder_change"
const val STEP_REMINDER_PICK = "reminder_pick"
const val STEP_DONE = "done"
/** Steps that only make sense while the Reminders screen is open. */
val REMINDER_SCREEN_STEPS = setOf(STEP_REMINDER_DEFAULT, STEP_REMINDER_CHANGE, STEP_REMINDER_PICK)
const val EVENT_REMINDER_PICKER_OPENED = "reminder_picker_opened"
const val EVENT_REMINDER_SAVED = "reminder_saved"
const val TARGET_REMINDERS_CARD = "reminders_card"
const val TARGET_REMINDER_ROW = "reminder_row"
const val TARGET_REMINDER_CHANGE = "reminder_change_button"
const val EVENT_SEGMENT_ALL = "segment_all"
const val EVENT_SHEET_OPENED = "sheet_opened"
const val EVENT_SCHEDULE_CREATED = "schedule_created"

const val TARGET_TODAY_SUMMARY = "today_summary"
const val TARGET_PEOPLE_SEGMENTS = "people_segments"
const val TARGET_PERMISSIONS = "settings_permissions"
const val TARGET_TAB_PREFIX = "tab_"
const val TARGET_CREATED_SCHEDULE = "created_schedule"
const val TARGET_TODAY_CREATED = "today_created"
const val TARGET_CONTACT_LIST = "contact_list"
const val TARGET_SHEET_TITLE = "sheet_title"
const val TARGET_SHEET_DUE = "sheet_due"
const val TARGET_SHEET_TIME = "sheet_time"
const val TARGET_SHEET_NOTES = "sheet_notes"
const val TARGET_SHEET_RECURRENCE = "sheet_recurrence"
const val TARGET_SHEET_CREATE = "sheet_create"
