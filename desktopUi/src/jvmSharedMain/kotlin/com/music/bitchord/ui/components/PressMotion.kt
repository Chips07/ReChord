package com.music.bitchord.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.HoverInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * Whether the app's "Reduce animation" is on: presses and swaps then answer without moving, and
 * only the hover wash is left. Provided once at the window's root.
 */
val LocalReduceMotion = compositionLocalOf { false }

/**
 * How every button in the app answers a hand on it, in one vocabulary: a press sinks it a little
 * on a stiff spring and lets it go with a small overshoot, the pointer lays a faint wash over it,
 * and keyboard focus rings it. Drawn only — the layout never moves.
 *
 * Installed as the window's [androidx.compose.foundation.LocalIndication], so every plain
 * `clickable` gets it; the player's glyphs, which draw their own hover disc, take [PressOnly].
 */
class ReChordIndication(private val wash: Boolean = true) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode =
        PressMotionNode(interactionSource, wash)

    override fun equals(other: Any?): Boolean = other is ReChordIndication && other.wash == wash
    override fun hashCode(): Int = wash.hashCode()

    companion object {
        /** The default: press, hover wash and focus ring. */
        val Default = ReChordIndication(wash = true)

        /** Press and focus only, for a control that lights its own hover. */
        val PressOnly = ReChordIndication(wash = false)
    }
}

private class PressMotionNode(
    private val source: InteractionSource,
    private val wash: Boolean,
) : Modifier.Node(), DrawModifierNode, CompositionLocalConsumerModifierNode {

    private val scale = Animatable(1f)
    private val hover = Animatable(0f)
    private var focused = false

    override fun onAttach() {
        coroutineScope.launch {
            var presses = 0
            var hovers = 0
            var focuses = 0
            source.interactions.collect { interaction ->
                val still = currentValueOf(LocalReduceMotion)
                when (interaction) {
                    is PressInteraction.Press -> {
                        presses++
                        if (!still) launch { scale.animateTo(PRESSED_SCALE, PRESS_SPRING) }
                    }
                    is PressInteraction.Release, is PressInteraction.Cancel -> {
                        presses = (presses - 1).coerceAtLeast(0)
                        if (presses == 0) launch { scale.animateTo(1f, RELEASE_SPRING) }
                    }
                    is HoverInteraction.Enter -> {
                        hovers++
                        launch { hover.animateTo(1f, tween(HOVER_MS)) }
                    }
                    is HoverInteraction.Exit -> {
                        hovers = (hovers - 1).coerceAtLeast(0)
                        if (hovers == 0) launch { hover.animateTo(0f, tween(HOVER_MS)) }
                    }
                    is FocusInteraction.Focus -> {
                        focuses++
                        focused = true
                        invalidateDraw()
                    }
                    is FocusInteraction.Unfocus -> {
                        focuses = (focuses - 1).coerceAtLeast(0)
                        focused = focuses > 0
                        invalidateDraw()
                    }
                }
            }
        }
    }

    override fun ContentDrawScope.draw() {
        val s = scale.value
        if (s != 1f) scale(s) { this@draw.drawContent() } else drawContent()
        val ink = currentValueOf(LocalContentColor)
        val corner = CornerRadius(minOf(size.minDimension / 2f, WASH_CORNER.toPx()))
        val h = hover.value
        if (wash && h > 0.01f) drawRoundRect(ink.copy(alpha = WASH_ALPHA * h), cornerRadius = corner)
        if (focused) {
            val stroke = FOCUS_RING.toPx()
            drawRoundRect(
                ink.copy(alpha = 0.6f),
                topLeft = androidx.compose.ui.geometry.Offset(stroke / 2, stroke / 2),
                size = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke),
                cornerRadius = corner,
                style = Stroke(stroke),
            )
        }
    }
}

/**
 * An icon that changes state (play ↔ pause, lyrics on ↔ off): the old one fades as the new one
 * grows in from 80%, so the change reads as the same control answering rather than a cut.
 */
@Composable
fun <T> SwapIcon(target: T, content: @Composable (T) -> Unit) {
    val still = LocalReduceMotion.current
    AnimatedContent(
        targetState = target,
        transitionSpec = {
            if (still) {
                fadeIn(tween(0)) togetherWith fadeOut(tween(0))
            } else {
                (fadeIn(tween(SWAP_MS)) + scaleIn(tween(SWAP_MS), initialScale = 0.8f)) togetherWith
                    fadeOut(tween(SWAP_MS / 2))
            }
        },
        label = "swapIcon",
    ) { content(it) }
}

/** A heart that pops when it turns on: up to 122% and back on a springy settle. Off is quiet. */
fun Modifier.likePop(liked: Boolean): Modifier = composed {
    val still = LocalReduceMotion.current
    val pop = remember { Animatable(1f) }
    val first = remember { booleanArrayOf(true) }
    LaunchedEffect(liked) {
        if (first[0]) {
            first[0] = false
            return@LaunchedEffect
        }
        if (liked && !still) {
            pop.animateTo(1.22f, spring(stiffness = Spring.StiffnessHigh))
            pop.animateTo(1f, spring(dampingRatio = 0.45f, stiffness = Spring.StiffnessMediumLow))
        }
    }
    graphicsLayer {
        scaleX = pop.value
        scaleY = pop.value
    }
}

private const val PRESSED_SCALE = 0.94f
private val PRESS_SPRING = spring<Float>(stiffness = 1400f)
private val RELEASE_SPRING = spring<Float>(dampingRatio = 0.55f, stiffness = 700f)
private const val HOVER_MS = 120
private const val SWAP_MS = 160
private const val WASH_ALPHA = 0.08f
private val WASH_CORNER = 10.dp
private val FOCUS_RING = 1.5.dp
