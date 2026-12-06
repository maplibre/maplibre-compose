package org.maplibre.compose.location

import kotlinx.library.watchdog.ExemptionReason
import kotlinx.library.watchdog.IntentionallyOpen

/**
 * A window that an XDG portal can use as the parent for a system dialog.
 *
 * Values may be added in minor releases; use an `else` branch when matching. The XDG portal
 * specification may add parent window kinds beyond [X11] and [Wayland].
 */
public sealed interface XdgPortalWindow {
  /** An X11 top-level window. */
  public data class X11(public val windowId: Long) : XdgPortalWindow {
    init {
      require(windowId > 0) { "An X11 window ID must be positive, was $windowId" }
    }
  }

  /**
   * A Wayland top-level surface that can export an xdg-foreign handle.
   *
   * The host owns the Wayland connection and event loop. It must keep the export alive while
   * `action` runs and release it afterward. Pass null to `action` when the compositor does not
   * support xdg-foreign.
   */
  @IntentionallyOpen(
    reason = ExemptionReason.API_DESIGN,
    description = "Implemented by Wayland hosts to export an xdg-foreign parent handle.",
  )
  public interface Wayland : XdgPortalWindow {
    /**
     * Exports an xdg-foreign handle for this window, passes it to [action], and releases it after
     * [action] returns. Passes `null` when the compositor does not support xdg-foreign.
     */
    public suspend fun <T> withXdgForeignHandle(action: suspend (String?) -> T): T
  }
}

/**
 * Keeps [XdgPortalWindow] open: callers' `when` needs an `else` branch. The library never returns
 * it.
 */
internal data object UnspecifiedXdgPortalWindow : XdgPortalWindow
