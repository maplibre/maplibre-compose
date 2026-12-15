package org.maplibre.compose.gradle.internal

/** What the build that compiled this plugin recorded about its release. */
internal object PluginInfo {
  /** The version of this plugin, which is the version of the MapLibre Compose libraries. */
  val Version: String by lazy { resource("version.txt") }

  /** The mln-rs Git revision inside the MapLibre Native FFI release these libraries run. */
  val MlnRsRevision: String by lazy { resource("mln-rs-revision.txt") }

  /** The Maven group of the MapLibre Compose libraries. */
  const val Group: String = "org.maplibre.compose"

  private fun resource(name: String): String {
    val path = "/org/maplibre/compose/gradle/$name"
    return checkNotNull(PluginInfo::class.java.getResourceAsStream(path)) {
        "The org.maplibre.compose Gradle plugin is missing its resource $path."
      }
      .use { it.readBytes().decodeToString().trim() }
  }
}
