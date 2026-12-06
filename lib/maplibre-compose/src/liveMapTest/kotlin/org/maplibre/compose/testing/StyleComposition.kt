package org.maplibre.compose.testing

import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withRunningRecomposer
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalGraphicsContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.MaplibreComposable
import org.maplibre.compose.style.StyleOptions
import org.maplibre.compose.style.internal.BaseStyleContext
import org.maplibre.compose.style.internal.FontScaleGlobalState
import org.maplibre.compose.style.internal.LayerDefinition
import org.maplibre.compose.style.internal.MapNodeApplier
import org.maplibre.compose.style.internal.StyleContent
import org.maplibre.compose.style.internal.StyleNode
import org.maplibre.compose.style.internal.StyleSnapshot
import org.maplibre.compose.style.internal.resolveFor

/** What a style composition declared in one revision, read as the engine receives it. */
internal class ComposedStyle(val revision: StyleSnapshot) {
  /**
   * Each declared layer object by ID, in declaration order, with its transitions scaled by the
   * composition's animator duration scale.
   */
  val layers: Map<String, JsonObject> =
    revision.layers.associate {
      it.definition.id to it.definition.resolveFor(revision.animatorDurationScale)
    }

  /** The IDs of the declared style images. */
  val imageIds: Set<String> = revision.images.mapTo(mutableSetOf()) { it.id }

  /** The global state that the revision sets: the font scale, once the composition reads one. */
  val globalStateValues: Map<String, JsonElement> =
    revision.fontScale?.let { mapOf(FontScaleGlobalState to JsonPrimitive(it)) }.orEmpty()

  fun getLayer(id: String): LayerDefinition? =
    revision.layers.firstOrNull { it.definition.id == id }?.definition
}

/**
 * Composes [content] once against [style] and returns the revision it publishes. With [thenChange],
 * runs it with that revision, recomposes, and returns the revision that follows. [onRevision] sees
 * each revision taken while frames run.
 */
internal suspend fun composeStyle(
  style: BaseStyleContext = BaseStyleContext(),
  styleOptions: () -> StyleOptions = { StyleOptions.Standard },
  thenChange: ((ComposedStyle) -> Unit)? = null,
  graphicsContext: GraphicsContext? = null,
  density: () -> Density = { Density(1f) },
  onRevision: (StyleSnapshot) -> Unit = {},
  awaitRevision: (StyleSnapshot) -> Boolean = { true },
  content: @Composable @MaplibreComposable () -> Unit = {},
): ComposedStyle {
  val frameClock = BroadcastFrameClock()
  return withContext(frameClock) {
    withRunningRecomposer { recomposer ->
      var revision: StyleSnapshot? = null
      val rootNode = StyleNode(style, imageScope = this)
      val composition = Composition(MapNodeApplier(rootNode), recomposer)
      try {
        composition.setContent {
          CompositionLocalProvider(
            *if (graphicsContext != null) arrayOf(LocalGraphicsContext provides graphicsContext)
            else emptyArray(),
            LocalDensity provides density(),
            LocalLayoutDirection provides LayoutDirection.Ltr,
          ) {
            StyleContent(
              rootNode,
              styleOptions = styleOptions,
              content = content,
            )
          }
        }
        var frame = 0L
        suspend fun pumpFrames(): ComposedStyle {
          withTimeout(30.seconds) {
            do {
              if (frameClock.hasAwaiters) frameClock.sendFrame(frame++)
              delay(1)
              rootNode.takeRevision()?.let {
                revision = it
                onRevision(it)
              }
            } while (
              recomposer.hasPendingWork ||
                revision?.let { !it.imagesPending && awaitRevision(it) } != true
            )
            recomposer.awaitIdle()
          }
          return ComposedStyle(requireNotNull(revision))
        }
        val first = pumpFrames()
        if (thenChange == null) first
        else {
          thenChange(first)
          Snapshot.sendApplyNotifications()
          pumpFrames()
        }
      } finally {
        rootNode.close()
        composition.dispose()
      }
    }
  }
}
