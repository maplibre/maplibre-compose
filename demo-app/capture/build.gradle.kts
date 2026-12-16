plugins {
  id("module-conventions")
  id(libs.plugins.kotlin.jvm.get().pluginId)
  id(libs.plugins.kotlin.composeCompiler.get().pluginId)
  id(libs.plugins.compose.get().pluginId)
  id("org.maplibre.compose")
  application
}

val desktopHostPlatform = DesktopHostPlatform.current()

kotlin {
  jvmToolchain(libs.versions.java.toolchain.get().toInt())
  compilerOptions { jvmTarget = project.getDesktopJvmTarget() }
}

dependencies {
  implementation(project(":demo-app:common"))
  implementation(project(":lib:maplibre-compose"))
  implementation(libs.jetbrains.compose.desktop)
  implementation(libs.kotlinx.coroutines.swing)
  implementation(libs.kotlinx.serialization.json)

  runtimeOnly(project(":lib:${desktopHostPlatform.runtimeArtifactId}"))

  testImplementation(kotlin("test"))
}

application {
  mainClass = "org.maplibre.compose.capture.MainKt"
  applicationName = "capture"
  // The map runtime posts to the AWT event thread; the tool never opens a window.
  applicationDefaultJvmArgs = listOf("-Djava.awt.headless=true")
}

// Script and output paths on the command line are relative to the repository root.
tasks.named<JavaExec>("run") { workingDir = rootProject.layout.projectDirectory.asFile }
