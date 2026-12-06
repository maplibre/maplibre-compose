package org.maplibre.compose.style.internal

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ComposeNode
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalContext
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.currentCompositionLocalContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import org.maplibre.compose.MaplibreComposable
import org.maplibre.compose.style.StyleOptions

/**
 * Composes [content] against [maybeStyle], the loaded style, whose base resources and environment
 * [baseStyle] reads. Each revision the composition commits is published in the returned state and
 * passed to [applyRevision] with the style it was composed against. A new [maybeStyle] or [content]
 * starts a new composition; a null style or one that has unloaded composes nothing.
 */
@Composable
internal fun <S : Any> rememberStyleComposition(
  maybeStyle: S?,
  baseStyle: (S) -> BaseStyleContext,
  styleOptions: () -> StyleOptions = { StyleOptions.Standard },
  replaceableSourceIds: Set<String> = emptySet(),
  replaceableLayerIds: Set<String> = emptySet(),
  compositionLocals: CompositionLocalContext = currentCompositionLocalContext,
  applyRevision: suspend (S, StyleSnapshot) -> Unit = { _, _ -> },
  content: @Composable @MaplibreComposable () -> Unit,
): State<StyleSnapshot?> {
  // This is observed by click dispatch, not by the reconciliation scheduler.
  val revisionState = remember(content, maybeStyle) { mutableStateOf<StyleSnapshot?>(null) }
  val compositionContext = rememberCompositionContext()
  val scope = rememberCoroutineScope()
  val readBaseStyle by rememberUpdatedState(baseStyle)
  val readStyleOptions by rememberUpdatedState(styleOptions)
  val currentLocals by rememberUpdatedState(compositionLocals)
  val apply by rememberUpdatedState(applyRevision)

  DisposableEffect(content, maybeStyle) {
    val style = maybeStyle ?: return@DisposableEffect onDispose {}
    val context = readBaseStyle(style)
    if (!context.isLoaded) return@DisposableEffect onDispose {}
    val changes = Channel<Unit>(Channel.CONFLATED)
    val rootNode =
      StyleNode(
        context,
        scope,
        replaceableSourceIds,
        replaceableLayerIds,
        invalidated = { changes.trySend(Unit).getOrThrow() },
      )
    val composition = Composition(MapNodeApplier(rootNode), compositionContext)
    fun dispose() {
      // Stop declarations first so disposal cannot clear the retained map's content.
      rootNode.close()
      changes.cancel()
      composition.dispose()
    }
    try {
      composition.setContent {
        CompositionLocalProvider(currentLocals) {
          StyleContent(
            rootNode = rootNode,
            styleOptions = { readStyleOptions() },
            content = content,
          )
        }
      }
    } catch (error: Throwable) {
      dispose()
      throw error
    }
    val installer = scope.launch {
      try {
        for (change in changes) {
          val revision = rootNode.takeRevision() ?: continue
          revisionState.value = revision
          apply(style, revision)
        }
      } finally {
        dispose()
      }
    }
    onDispose {
      installer.cancel()
      // Accepted commits can outlive cancellation; live composition effects cannot.
      dispose()
    }
  }
  return revisionState
}

@Composable
internal fun StyleContent(
  rootNode: StyleNode,
  styleOptions: () -> StyleOptions = { StyleOptions.Standard },
  content: @Composable @MaplibreComposable () -> Unit,
) {
  // Lint false positive (AGP 9.5): on non-Android targets FontScaling is a typealias for the
  // @RestrictTo FontScalingLinear.
  @Suppress("RestrictedApi") val fontScale = LocalDensity.current.fontScale
  StyleEnvironmentObserver(
    rootNode = rootNode,
    fontScale = fontScale,
    styleOptions = styleOptions,
  )
  CompositionLocalProvider(
    LocalStyleNode provides rootNode,
    LocalStyleFontScale provides fontScale,
  ) {
    content()
  }
}

/**
 * Isolated composable scope so reading [styleOptions] or animatorDurationScale only recomposes this
 * environment node, never the user's layer `content` tree.
 */
@Composable
private fun StyleEnvironmentObserver(
  rootNode: StyleNode,
  fontScale: Float,
  styleOptions: () -> StyleOptions,
) {
  val animatorDurationScale = rootNode.style.animatorDurationScale
  val options = styleOptions()
  ComposeNode<StyleEnvironmentNode, MapNodeApplier>(
    factory = ::StyleEnvironmentNode,
    update = {
      set(fontScale) { this.fontScale = it }
      set(animatorDurationScale) { this.animatorDurationScale = it }
      set(options) { this.styleOptions = it }
    },
  )
}

internal val LocalStyleNode = staticCompositionLocalOf<StyleNode?> { null }
