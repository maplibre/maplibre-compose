import org.jetbrains.compose.reload.gradle.ComposeHotRun

plugins {
  id("module-conventions")
  id(libs.plugins.kotlin.jvm.get().pluginId)
  id(libs.plugins.kotlin.composeCompiler.get().pluginId)
  id(libs.plugins.compose.get().pluginId)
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

  runtimeOnly(project(":lib:${desktopHostPlatform.runtimeArtifactId}"))
  runtimeOnly(project(":lib:${desktopHostPlatform.locationRuntimeArtifactId}"))
}

tasks.withType<ComposeHotRun>().configureEach {
  mainClass = "org.maplibre.compose.demoapp.MainKt"
  jvmArgs(NATIVE_ACCESS_JVM_ARGS)
}

compose.desktop {
  application {
    mainClass = "org.maplibre.compose.demoapp.MainKt"
    jvmArgs += NATIVE_ACCESS_JVM_ARGS
    nativeDistributions {
      // jpackage requires a numeric major version >= 1, so fall back from 0.0.0-SNAPSHOT.
      val numeric = project.version.toString().substringBefore('-')
      packageVersion = if (numeric.startsWith("0.")) "1.0.0" else numeric
    }
  }
}
