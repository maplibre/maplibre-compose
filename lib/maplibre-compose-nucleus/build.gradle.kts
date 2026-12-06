plugins {
  id("library-conventions")
  id(libs.plugins.kotlin.jvm.get().pluginId)
  id(libs.plugins.kotlin.composeCompiler.get().pluginId)
  id(libs.plugins.compose.get().pluginId)
  id(libs.plugins.mavenPublish.get().pluginId)
}

mavenPublishing {
  pom {
    name = "MapLibre Compose Nucleus"
    description = "Nucleus desktop window integration for MapLibre Compose."
    url = "https://github.com/maplibre/maplibre-compose"
  }
}

kotlin {
  compilerOptions { jvmTarget = project.getDesktopJvmTarget() }
}

dependencies {
  api(project(":lib:maplibre-compose"))
  implementation(libs.jetbrains.compose.runtime)
  implementation(libs.kotlinx.coroutines.core)
  implementation(libs.nucleus.windowRuntime)

  testImplementation(kotlin("test"))
  testImplementation(libs.jetbrains.compose.ui.test)
  testImplementation(libs.jetbrains.compose.desktop)
  testImplementation(libs.kotlinx.coroutines.test)
}

tasks.register("jvmTest") { dependsOn(tasks.test) }
