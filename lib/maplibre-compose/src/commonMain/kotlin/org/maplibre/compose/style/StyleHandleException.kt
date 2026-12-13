package org.maplibre.compose.style

/**
 * The engine rejected a style command that the caller waited for, such as a source definition in
 * [org.maplibre.compose.style.StyleSources.add], or failed a query.
 *
 * Calls that correct code never makes throw [IllegalArgumentException] or [IllegalStateException]
 * instead: for example, writing a resource that the style content declares, or using a closed map
 * state. A command that finds no ready style, or whose loaded style changes before it runs, does
 * nothing and logs a warning. A handle whose loaded style has reloaded reads null and ignores
 * writes. Coroutine cancellation retains its cancellation exception. Engine rejections of commands
 * nothing waits for are logged and retain the previous value.
 */
public class StyleHandleException internal constructor(message: String, cause: Throwable? = null) :
  RuntimeException(message, cause)
