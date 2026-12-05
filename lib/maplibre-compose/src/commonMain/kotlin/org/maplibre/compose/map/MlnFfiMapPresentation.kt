package org.maplibre.compose.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import kotlinx.coroutines.CancellationException
import org.maplibre.compose.interaction.internal.FeatureClickDispatcher
import org.maplibre.compose.interaction.internal.GestureInputTarget
import org.maplibre.compose.interaction.internal.MapInputAttachment
import org.maplibre.compose.interaction.internal.RecognizedMapInput
import org.maplibre.compose.interaction.internal.captureClickTarget
import org.maplibre.compose.mlnffi.MapRenderBackend
import org.maplibre.compose.style.StyleBinding
import org.maplibre.compose.style.rememberStyleComposition
import org.maplibre.compose.style.toBaseStyleContext

/**
 * Presents [state] through its MapLibre session: style composition, callbacks, recognized input,
 * and the session's attachment. [content] receives the session, the click dispatcher, and whether
 * the session can present frames. Returns null while [state] is closed or another map presents it.
 *
 * A change of [renderBackend] or of the density recreates the native map.
 */
@Composable
internal fun <T> MlnFfiMapPresentation(
  renderBackend: MapRenderBackend,
  state: MapState,
  presentationOwner: MapPresentationOwnerToken,
  options: MapViewOptions,
  content: @Composable (MlnFfiMapSession, FeatureClickDispatcher, Boolean) -> T,
): T? {
  if (state.isClosed) return null
  val scaleFactor = LocalDensity.current.density.toDouble()
  return key(renderBackend to scaleFactor, presentationOwner) {
    val attachment =
      remember(state, presentationOwner) { MapStateAttachment(state, presentationOwner) }
    // The other map may be leaving in this same recomposition, and then this map takes over its
    // engine. Until the apply phase settles which, touching that engine would disturb a live map.
    if (!attachment.isReserved && state.lifecycle.isPresentedByOtherOwner(presentationOwner)) {
      null
    } else {
      // The dispatcher reads this state directly: a click can arrive between the style binding's
      // invalidation and the recomposition that clears it.
      val rememberedStyleState = remember { mutableStateOf<StyleBinding?>(null) }
      var rememberedStyle by rememberedStyleState
      val desiredRevisionState =
        rememberStyleComposition(
          content = state.styleContent,
          maybeStyle = rememberedStyle,
          baseStyle = StyleBinding::toBaseStyleContext,
          replaceableSourceIds =
            state.style.declaredRevision.sources.mapTo(mutableSetOf()) { it.id },
          replaceableLayerIds =
            state.style.declaredRevision.layers.mapTo(mutableSetOf()) { it.definition.id },
          applyRevision = { style, revision ->
            // A loaded engine can receive content before its physical presentation is published.
            val map = state.lifecycle.currentAdapter()
            if (map != null && state.styleAuthority.style.currentLoadedStyle() === style) {
              state.styleAuthority.applyStyleRevision(map, style, revision)
            }
          },
        )
      val mapAttachment = state.currentMapAttachment
      val currentInteractions = rememberUpdatedState(options.interactions)
      SideEffect { state.gestureAuthority.updateConfiguration(options.interactions.camera) }
      // The style subcomposition publishes into a revision state it re-creates per loaded style,
      // and the dispatcher must keep its identity because the pointer input holding it does not
      // restart.
      val currentDesiredRevision = rememberUpdatedState(desiredRevisionState)
      val clickDispatcher =
        remember(state) {
          FeatureClickDispatcher(
            captureTarget = { state.captureClickTarget(rememberedStyleState) },
            desiredRevision = currentDesiredRevision,
            interactions = currentInteractions,
          )
        }
      val inputScope = rememberCoroutineScope()
      DisposableEffect(mapAttachment, clickDispatcher) {
        val presented = mapAttachment ?: return@DisposableEffect onDispose {}
        val target =
          presented.adapter as? GestureInputTarget ?: return@DisposableEffect onDispose {}
        val input =
          RecognizedMapInput(
            target,
            clickDispatcher::capture,
            { currentInteractions.value },
            inputScope,
          )
        state.recognizedInput = input
        state.inputAttachment =
          MapInputAttachment(
            target,
            clickDispatcher::capture,
            { currentInteractions.value },
            { engaged -> state.attachmentAuthority.setEngaged(presented.adapter, engaged) },
          )
        onDispose {
          input.cancel()
          if (state.recognizedInput === input) state.recognizedInput = null
          if (state.inputAttachment?.target === target) state.inputAttachment = null
        }
      }
      val callbacks =
        remember(attachment, mapAttachment) {
          MapStateCallbacks(state) { map, style ->
            rememberedStyle = style
            state.attachmentAuthority.synchronizeCamera(map)
          }
        }
      val publish: (MlnFfiMapSession) -> Unit = publish@{ session ->
        if (state.isClosed) return@publish
        session.setViewportInsets(options.viewportInsets)
        session.setCameraConstraints(options.cameraConstraints)
        session.setRenderSettings(options.renderOptions)
        session.setTileLodSettings(options.renderOptions.tileLod)
        attachment.publish(session)
      }
      val reset: () -> Unit = {
        attachment.release()
        rememberedStyle = null
      }

      val prepared = remember { mutableStateOf(false) }
      val layoutDirection = LocalLayoutDirection.current
      val baseStyle = state.style.baseStyle
      val session =
        state.lifecycle.adapter {
          MlnFfiMapSession(
            lifecycleAuthority = state.lifecycle,
            callbacks = callbacks,
            renderBackend = renderBackend,
            scaleFactor = scaleFactor,
            layoutDirection = layoutDirection,
            owner = state.runtime.mlnFfiRuntime,
          )
        } as MlnFfiMapSession
      session.durableCallbacks = state.durableStyleCallbacks()
      session.callbacks = callbacks
      session.layoutDirection = layoutDirection
      val currentCallbacks = rememberUpdatedState(callbacks)
      val currentPublish = rememberUpdatedState(publish)
      val currentReset = rememberUpdatedState(reset)

      DisposableEffect(session) {
        session.preparePresentation()
        prepared.value = true
        onDispose { currentReset.value() }
      }

      // Must run in the apply phase, not from a coroutine: the unload has to precede the content
      // subcomposition inserting layers, or a style switch inserts them against the base style
      // being replaced (see #269).
      SideEffect { session.setBaseStyle(baseStyle) }
      SideEffect {
        if (!session.isPresentationPublished) {
          session.setCameraPosition(Snapshot.withoutReadObservation { state.cameraPosition })
        }
        if (
          session.beginPresentationAttachment(renderBackend, scaleFactor) &&
            session.isPresentationPublished
        ) {
          currentPublish.value(session)
        }
      }
      LaunchedEffect(session) {
        try {
          session.attachPresentation(renderBackend, scaleFactor)
          // A previous presentation's detachment may have installed the durable callbacks after
          // this composition installed its own.
          session.callbacks = currentCallbacks.value
          if (!session.isPresentationPublished) {
            currentPublish.value(session)
            if (state.currentMapAttachment?.adapter !== session) return@LaunchedEffect
          }
          session.publishRetainedStyle()
        } catch (error: CancellationException) {
          throw error
        } catch (error: Throwable) {
          callbacks.onStyleFailed(session, error.message)
        }
      }

      content(session, clickDispatcher, prepared.value && session.canPresentFrames)
    }
  }
}

/**
 * Holds one presentation reservation of [state] while this object is remembered.
 *
 * It reserves in the apply phase rather than during composition. Compose forgets removed groups
 * before it remembers new ones, so when a recomposition replaces the group that holds a map, the
 * old map releases [state] before the new one reserves it. Two maps that stay in composition
 * together still conflict.
 */
private class MapStateAttachment(
  val state: MapState,
  private val owner: MapPresentationOwnerToken,
) : RememberObserver {
  private var token: MapPresentationToken? = null

  /** Whether the apply phase has reserved [state] for this presentation. */
  var isReserved by mutableStateOf(false)
    private set

  override fun onRemembered() {
    token = state.reservePresentation(owner)
    isReserved = true
  }

  override fun onForgotten() {
    release()
  }

  override fun onAbandoned() = Unit

  fun publish(map: MapAdapter) {
    state.publishPresentation(checkNotNull(token) { "The map presentation is not reserved" }, map)
  }

  fun release(map: MapAdapter? = null) {
    token?.let { state.releasePresentation(it, map) }
  }
}
