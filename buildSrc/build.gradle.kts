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
// Compiling its sources
// here too lets this build's own modules apply it.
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

val mlnRsRevisionResource =
  tasks.register("mlnRsRevisionResource") {
    val revision = libs.versions.maplibre.mlnRs
    val output = layout.buildDirectory.dir("generated/mlnRsRevision")
    inputs.property("revision", revision)
    outputs.dir(output)
    doLast {
      val file = output.get().file("org/maplibre/compose/gradle/mln-rs-revision.txt").asFile
      file.parentFile.mkdirs()
      file.writeText(revision.get() + "\n")
    }
  }

sourceSets.main {
  resources.srcDir(mlnRsRevisionResource)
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
