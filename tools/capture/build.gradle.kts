import java.io.File

plugins {
  id("module-conventions")
  id(libs.plugins.kotlin.jvm.get().pluginId)
  id(libs.plugins.kotlin.composeCompiler.get().pluginId)
  id(libs.plugins.compose.get().pluginId)
  id("org.maplibre.compose")
}

val desktopHostPlatform = DesktopHostPlatform.current()

maplibreCompose {
  mapPlugin {
    packageName = "org.maplibre.compose.capture.plugin"
    cargo {
      crateDirectory = rootProject.layout.projectDirectory.dir("demo-app/common/plugin")
      // Mise's sccache shim rejects the tool configuration inside Cargo's Git checkouts.
      environment.put("RUSTC_WRAPPER", "")
    }
    generateLayers()
  }
}

kotlin {
  jvmToolchain(libs.versions.java.toolchain.get().toInt())
  compilerOptions { jvmTarget = project.getDesktopJvmTarget() }
}

// The release reel draws the demo's ferry model.
tasks.processResources {
  from(
    rootProject.layout.projectDirectory.file(
      "demo-app/common/src/commonMain/composeResources/files/wsf-ferry.glb",
    ),
  )
}

dependencies {
  implementation(project(":lib:maplibre-compose"))
  implementation(project(":lib:maplibre-compose-extra-plugins"))
  implementation(project(":lib:location"))
  implementation(libs.jetbrains.compose.desktop)
  implementation(libs.kotlinx.coroutines.core)
  implementation(libs.kotlinx.serialization.json)
  implementation(libs.spatialk.geojson)

  runtimeOnly(project(":lib:${desktopHostPlatform.runtimeArtifactId}"))

  testImplementation(kotlin("test"))
}

// Writes a Java @argfile containing the resolved runtime classpath so `mise run capture` launches
// `java` directly without flattening JAR basenames (Compose Multiplatform shares basenames across
// groups) or fighting Gradle's `--args` quoting.
tasks.register("writeLauncher") {
  val runtimeClasspath = configurations.named("runtimeClasspath")
  val jarTask = tasks.named<Jar>("jar")
  val argfile = layout.buildDirectory.file("capture.argfile")
  dependsOn(jarTask)
  inputs.files(runtimeClasspath, jarTask)
  outputs.file(argfile)
  doLast {
    val classpath =
      (jarTask.get().outputs.files + runtimeClasspath.get().files).joinToString(
        File.pathSeparator,
      ) {
        it.absolutePath
      }
    val escaped = classpath.replace("\\", "\\\\").replace("\"", "\\\"")
    val output = argfile.get().asFile
    output.parentFile.mkdirs()
    output.writeText("-cp\n\"$escaped\"\n")
  }
}

tasks.test {
  useJUnitPlatform()
  jvmArgs(NATIVE_ACCESS_JVM_ARGS)
}
