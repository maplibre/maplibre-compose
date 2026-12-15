plugins { `kotlin-dsl` }

repositories {
  mavenCentral()
  gradlePluginPortal()
  google()
}

java {
  sourceCompatibility = JavaVersion.VERSION_21
  targetCompatibility = JavaVersion.VERSION_21
}

kotlin { compilerOptions { jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21 } }

// The org.maplibre.compose Gradle plugin is published from lib/maplibre-compose-gradle-plugin.
// Compiling its sources here too lets this build's own modules apply it.
kotlin {
  sourceSets.main { kotlin.srcDir("../lib/maplibre-compose-gradle-plugin/src/main/kotlin") }
}

gradlePlugin {
  plugins {
    register("maplibreCompose") {
      id = "org.maplibre.compose"
      implementationClass = "org.maplibre.compose.gradle.MaplibreComposeGradlePlugin"
    }
  }
}

// The version that module-conventions gives every module: a -P flag, or else the placeholder.
val pluginVersion =
  providers
    .gradleProperty("maplibreVersion")
    .orElse(
      providers.fileContents(layout.projectDirectory.file("../gradle.properties")).asText.map {
        it.lineSequence().first { line -> line.startsWith("maplibreVersion=") }.substringAfter('=')
      },
    )
    .get()

// What the plugin reads about its own release (PluginInfo).
val pluginInfoResources =
  tasks.register("pluginInfoResources") {
    val revision = libs.versions.maplibre.mlnRs
    val output = layout.buildDirectory.dir("generated/pluginInfo")
    inputs.property("revision", revision)
    inputs.property("version", pluginVersion)
    outputs.dir(output)
    doLast {
      val directory = output.get().dir("org/maplibre/compose/gradle").asFile
      directory.mkdirs()
      directory.resolve("mln-rs-revision.txt").writeText(revision.get() + "\n")
      directory.resolve("version.txt").writeText(pluginVersion + "\n")
    }
  }

sourceSets.main {
  resources.srcDir(pluginInfoResources)
  resources.srcDir("../lib/maplibre-compose-gradle-plugin/src/main/resources")
}

dependencies {
  pluginImplementation(libs.plugins.android.application)
  pluginImplementation(libs.plugins.android.library)
  pluginImplementation(libs.plugins.android.lint)
  pluginImplementation(libs.plugins.android.composeScreenshot)
  pluginImplementation(libs.plugins.compose)
  pluginImplementation(libs.plugins.detekt)
  pluginImplementation(libs.plugins.dokka)
  pluginImplementation(libs.plugins.kotlin.jvm)
  pluginImplementation(libs.plugins.kotlin.libraryApiWatchdog)
  pluginImplementation(libs.plugins.kotlin.multiplatform)
  pluginImplementation(libs.plugins.kotlin.serialization)
  pluginImplementation(libs.plugins.kotlin.samWithReceiver)
  pluginImplementation(libs.plugins.kotlin.composeCompiler)
  pluginImplementation(libs.plugins.mavenPublish)
  pluginImplementation(libs.plugins.nucleus)
}

fun DependencyHandlerScope.pluginImplementation(notation: Provider<PluginDependency>) {
  val id = notation.get().pluginId
  val version = notation.get().version
  implementation("$id:$id.gradle.plugin:$version")
}
