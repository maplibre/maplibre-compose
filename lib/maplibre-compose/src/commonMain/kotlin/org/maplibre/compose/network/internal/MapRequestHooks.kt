package org.maplibre.compose.network.internal

import org.maplibre.compose.network.MapRequestRules
import org.maplibre.compose.network.MapResourceKind
import org.maplibre.compose.network.MapResourceRequest
import org.maplibre.compose.network.RuleKinds
import org.maplibre.nativeffi.HttpHeader
import org.maplibre.nativeffi.HttpHeaderRule
import org.maplibre.nativeffi.ResourceKind
import org.maplibre.nativeffi.ResourceKindFlag
import org.maplibre.nativeffi.ResourceTransform
import org.maplibre.nativeffi.ResourceTransformRule
import org.maplibre.nativeffi.RuntimeHandle
import org.maplibre.nativeffi.UrlMatchFlag
import org.maplibre.nativeffi.UrlQueryParameter

/**
 * Installs the URL and header transforms for the interceptor in [config].
 *
 * [MapRequestRules] become MapLibre Native's own rules, which run no Kotlin code per request. Any
 * other interceptor becomes callbacks where supported by the platform's FFI binding.
 */
internal fun RuntimeHandle.installRequestInterceptor(config: MapResourceConfig) {
  when (val interceptor = config.interceptor) {
    null -> Unit
    is MapRequestRules -> installRules(interceptor)
    else -> installCallbacks(config)
  }
}

private fun RuntimeHandle.installRules(rules: MapRequestRules) {
  val headerRules = rules.toHttpHeaderRules()
  if (headerRules.isNotEmpty()) installHttpHeaderRules(headerRules)
  rules.toResourceTransform()?.let { discarding.setResourceTransform(it) }
}

private fun RuntimeHandle.installCallbacks(config: MapResourceConfig) {
  installHttpHeaderCallback(config)
  discarding.setResourceTransform(
    ResourceTransform(
      callback = { kind, url, request ->
        // A request released without an answer fails, so an unchanged URL completes too.
        request.use {
          val mapRequest = MapResourceRequest(url, kind.toCommon())
          it.complete(config.interceptor.rewrittenUrl(mapRequest))
        }
      },
    ),
  )
}

internal expect fun RuntimeHandle.installHttpHeaderRules(rules: List<HttpHeaderRule>)

internal expect fun RuntimeHandle.installHttpHeaderCallback(config: MapResourceConfig)

/** The query parameter rules as a native resource transform, or null when there are none. */
internal fun MapRequestRules.toResourceTransform(): ResourceTransform? =
  queryParameterRules
    .takeIf { it.isNotEmpty() }
    ?.let { rules ->
      ResourceTransform(
        rules =
          rules.map { rule ->
            ResourceTransformRule(
              kinds = rule.kinds.toFlags(),
              flags = UrlMatchFlag.GLOB,
              url = rule.urlPattern,
              parameters = rule.values.map { (name, value) -> UrlQueryParameter(name, value) },
            )
          },
      )
    }

/** The header rules as native FFI rules. */
internal fun MapRequestRules.toHttpHeaderRules(): List<HttpHeaderRule> = headerRules.map { rule ->
  HttpHeaderRule(
    kinds = rule.kinds.toFlags(),
    flags = UrlMatchFlag.GLOB,
    url = rule.urlPattern,
    headers = rule.values.map { (name, value) -> HttpHeader(name, value) },
  )
}

/** The native flags for [RuleKinds]. An empty set is no flags, which covers every kind. */
private fun Set<MapResourceKind>.toFlags(): ResourceKindFlag =
  fold(ResourceKindFlag.NONE) { flags, kind ->
    flags or
      when (kind) {
        MapResourceKind.Unknown -> ResourceKindFlag.UNKNOWN
        MapResourceKind.Style -> ResourceKindFlag.STYLE
        MapResourceKind.Source -> ResourceKindFlag.SOURCE
        MapResourceKind.Tile -> ResourceKindFlag.TILE
        MapResourceKind.Glyphs -> ResourceKindFlag.GLYPHS
        MapResourceKind.SpriteImage -> ResourceKindFlag.SPRITE_IMAGE
        MapResourceKind.SpriteJson -> ResourceKindFlag.SPRITE_JSON
        MapResourceKind.Image -> ResourceKindFlag.IMAGE
        else -> error("MapRequestRule accepts only RuleKinds, had $kind")
      }
  }

/** The kind with the same name, or the native number as decimal text. */
internal fun ResourceKind.toCommon(): MapResourceKind =
  when (this) {
    ResourceKind.UNKNOWN -> MapResourceKind.Unknown
    ResourceKind.STYLE -> MapResourceKind.Style
    ResourceKind.SOURCE -> MapResourceKind.Source
    ResourceKind.TILE -> MapResourceKind.Tile
    ResourceKind.GLYPHS -> MapResourceKind.Glyphs
    ResourceKind.SPRITE_JSON -> MapResourceKind.SpriteJson
    ResourceKind.SPRITE_IMAGE -> MapResourceKind.SpriteImage
    ResourceKind.IMAGE -> MapResourceKind.Image
    else -> MapResourceKind(rawValue.toString())
  }
