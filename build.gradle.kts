plugins {
  id(libs.plugins.dokka.get().pluginId)
  id("module-conventions")
}

dokka { moduleName = "MapLibre Compose API Reference" }

dependencies {
  dokka(project(":lib:maplibre-compose"))
  dokka(project(":lib:maplibre-compose-material3"))
  dokka(project(":lib:maplibre-compose-nucleus"))
  dokka(project(":lib:location"))
  dokka(project(":lib:location-runtime-gms"))
  dokka(project(":lib:location-runtime-hms"))
  dokka(project(":lib:location-runtime-linux"))
  dokka(project(":lib:location-runtime-macos"))
  dokka(project(":lib:location-runtime-windows"))
  dokka(project(":lib:maplibre-compose-gradle-plugin"))
}

// Installing a Playwright browser locks a file in the browser directory, and on Windows a locked
// file is unreadable. Every project's browser tests fingerprint that directory, so they wait for
// all of the installs, not only their own project's.
val playwrightInstalls = subprojects.map { project ->
  project.tasks.matching { it.name.startsWith("kotlinInstallPlaywright") }
}

subprojects {
  tasks.matching { it.name == "jsBrowserTest" }.configureEach { mustRunAfter(playwrightInstalls) }
}
