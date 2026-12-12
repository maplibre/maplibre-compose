package org.maplibre.compose.style.internal

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Identifies one base-style request, including a reload after engine destruction. */
internal class StyleRequestId

/** Controls drawing independently from the progress of the requested style. */
internal enum class StylePresentation {
  /** Render to initialize the engine while the surface remains hidden. */
  Hidden,
  /** Display the previous complete frame without rendering. */
  Retained,
  /** Render and display updates. */
  Live,
}

/** Tracks style readiness and preserves the previous presentation during replacement. */
internal class StyleLoadTracker {
  private var currentRequest = StyleRequestId()
  private var load: Load = Load.Loading

  var presentation by mutableStateOf(StylePresentation.Hidden)
    private set

  val requestId: StyleRequestId
    get() = currentRequest

  val isReady: Boolean
    get() = (load as? Load.Loaded)?.contentReady == true

  val contentReady: Boolean
    get() = isReady

  fun request(): StyleRequestId {
    currentRequest = StyleRequestId()
    load = Load.Loading
    retainPresentation()
    return currentRequest
  }

  /** A new surface waits for its current composition, even when the engine was retained. */
  fun resetPresentation() {
    presentation = StylePresentation.Hidden
    (load as? Load.Loaded)?.let { load = it.copy(contentReady = false) }
  }

  fun engineBecameUnavailable() {
    request()
    resetPresentation()
  }

  /**
   * Records that [identity] loaded for [request], and returns false instead when [request] is no
   * longer current or has already finished. Requests and completions run on main.
   */
  fun loaded(request: StyleRequestId, identity: StyleIdentity): Boolean {
    if (request !== currentRequest || load != Load.Loading) return false
    load = Load.Loaded(identity)
    return true
  }

  /** Returns true once the complete application revision for [identity] has reconciled. */
  fun reconciled(identity: StyleIdentity): Boolean {
    val current = load as? Load.Loaded ?: return false
    if (current.identity !== identity || current.contentReady) return false
    load = current.copy(contentReady = true)
    presentation = StylePresentation.Live
    return true
  }

  fun failed(request: StyleRequestId): Boolean {
    if (request !== currentRequest || load == Load.Failed || isReady) return false
    load = Load.Failed
    presentation = StylePresentation.Hidden
    return true
  }

  fun failed(identity: StyleIdentity) {
    val current = load as? Load.Loaded ?: return
    if (current.identity !== identity) return
    load = current.copy(contentReady = false)
    presentation = StylePresentation.Hidden
  }

  private fun retainPresentation() {
    if (presentation != StylePresentation.Hidden) presentation = StylePresentation.Retained
  }

  private sealed interface Load {
    data object Loading : Load

    data class Loaded(
      val identity: StyleIdentity,
      val contentReady: Boolean = false,
    ) : Load

    data object Failed : Load
  }
}
