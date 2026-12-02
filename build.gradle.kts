plugins {
  id(libs.plugins.dokka.get().pluginId)
  id("module-conventions")
}

dokka { moduleName = "MapLibre Compose API Reference" }

dependencies {
  dokka(project(":lib:maplibre-compose"))
  dokka(project(":lib:maplibre-compose-material3"))
  dokka(project(":lib:location"))
  dokka(project(":lib:location-runtime-gms"))
  dokka(project(":lib:location-runtime-hms"))
  dokka(project(":lib:location-runtime-linux"))
  dokka(project(":lib:location-runtime-macos"))
  dokka(project(":lib:location-runtime-windows"))
}

// Optional local mln-rs `target/c-web/gl` overlay for testing unreleased browser engine fixes.
providers.gradleProperty("maplibre.mlnRs.cWebDir").orNull?.let { path ->
  val cWebDir = file(path)
  require(cWebDir.isDirectory) { "maplibre.mlnRs.cWebDir does not exist: $cWebDir" }
  val overlayTargets =
    listOf(
      "kotlinNpmInstall" to
        layout.buildDirectory.dir("js/packages_imported/@maplibre/native-ffi-runtime"),
      "kotlinWasmNpmInstall" to
        layout.buildDirectory.dir("wasm/packages_imported/@maplibre/native-ffi-runtime"),
    )
  for ((taskName, runtimeRoot) in overlayTargets) {
    tasks
      .matching { it.name == taskName }
      .configureEach {
        inputs.dir(cWebDir).withPropertyName("mlnRsCWebDir")
        doLast {
          val packages = runtimeRoot.get().asFile.listFiles()?.filter { it.isDirectory }.orEmpty()
          for (targetDir in packages) {
            targetDir.resolve("snippets").deleteRecursively()
            cWebDir.copyRecursively(targetDir, overwrite = true)
          }
        }
      }
  }
  subprojects {
    tasks
      .matching {
        it.name == "prepareWebpackBundleForKotlinJsTests" ||
          it.name.endsWith("BrowserDevelopmentWebpack") ||
          it.name.endsWith("BrowserProductionWebpack") ||
          it.name.endsWith("BrowserTest")
      }
      .configureEach {
        inputs.dir(cWebDir).withPropertyName("mlnRsCWebDir")
      }
  }
}
