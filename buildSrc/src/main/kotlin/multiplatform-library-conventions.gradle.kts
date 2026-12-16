import org.jetbrains.kotlin.gradle.plugin.KotlinCompilation
import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType
import org.jetbrains.kotlin.gradle.targets.js.ir.KotlinJsIrTarget

plugins {
  id("library-conventions")
  id("org.jetbrains.kotlin.multiplatform")
  id("org.jetbrains.kotlin.plugin.serialization")
}

kotlin {
  compilerOptions {
    freeCompilerArgs.addAll("-Xexpect-actual-classes", "-Xconsistent-data-class-copy-visibility")
  }
}

// The Compose Gradle plugin copies the Skiko browser runtime into the resources of every Kotlin/JS
// compilation, so that an app's distribution can load it. A library's main resources are packaged
// into its published klib, so keep Skiko out of them; the app's own Compose plugin supplies it.
// Test compilations unpack their own copy.
plugins.withId("org.jetbrains.compose") {
  kotlin.targets.withType<KotlinJsIrTarget>().configureEach {
    if (platformType == KotlinPlatformType.js) {
      val main = compilations.getByName(KotlinCompilation.MAIN_COMPILATION_NAME)
      tasks.named<ProcessResources>(main.processResourcesTaskName) {
        exclude("skiko.wasm", "skiko.mjs", "skikod8.mjs", "js-skiko-reexport-symbols.mjs")
      }
    }
  }
}
