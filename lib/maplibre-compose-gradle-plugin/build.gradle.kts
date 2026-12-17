import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

plugins {
  id("library-conventions")
  id(libs.plugins.kotlin.jvm.get().pluginId)
  id(libs.plugins.kotlin.samWithReceiver.get().pluginId)
  `java-gradle-plugin`
  id(libs.plugins.mavenPublish.get().pluginId)
}

mavenPublishing {
  pom {
    name = "MapLibre Compose Gradle Plugin"
    description =
      "Gradle plugin for modules that use MapLibre Compose: version-matched library and runtime dependencies, desktop JVM setup, and packaging for Rust MapLibre plugins."
    url = "https://github.com/maplibre/maplibre-compose"
  }
}

gradlePlugin {
  plugins {
    register("maplibreCompose") {
      id = "org.maplibre.compose"
      implementationClass = "org.maplibre.compose.gradle.MaplibreComposeGradlePlugin"
    }
  }
}

// buildSrc compiles these sources too, with kotlin-dsl. This module compiles them the way
// kotlin-dsl does, without the plugin: kotlin-dsl warns on every build when the Kotlin Gradle
// plugin is newer than Gradle's own Kotlin.
samWithReceiver { annotation("org.gradle.api.HasImplicitReceiver") }

kotlin {
  // Matches the language version below, so the published plugin doesn't ask an applying build for
  // a newer standard library than its Gradle has.
  coreLibrariesVersion = "2.2.0"

  compilerOptions {
    // The oldest JVM that runs a Gradle version this plugin supports.
    jvmTarget = JvmTarget.JVM_17
    // A Gradle plugin runs with the Kotlin standard library inside Gradle, which is older than
    // this build's compiler. This build's compiler reports the old language version as deprecated.
    apiVersion = KotlinVersion.KOTLIN_2_2
    languageVersion = KotlinVersion.KOTLIN_2_2
    freeCompilerArgs.add("-Xsuppress-version-warnings")
  }
}

java {
  sourceCompatibility = JavaVersion.VERSION_17
  targetCompatibility = JavaVersion.VERSION_17
}

val pluginVersion = project.version.toString()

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

sourceSets.main { resources.srcDir(pluginInfoResources) }

fun pluginArtifact(plugin: Provider<PluginDependency>) = plugin.map {
  "${it.pluginId}:${it.pluginId}.gradle.plugin:${it.version}"
}

dependencies {
  compileOnly(gradleKotlinDsl())
  // An applying build brings its own Kotlin, Android, Compose, and Nucleus Gradle plugins.
  compileOnly(pluginArtifact(libs.plugins.kotlin.multiplatform))
  compileOnly(pluginArtifact(libs.plugins.android.application))
  compileOnly(pluginArtifact(libs.plugins.compose))
  compileOnly(pluginArtifact(libs.plugins.nucleus))

  testImplementation(kotlin("test"))
  testImplementation(gradleKotlinDsl())
  testImplementation(pluginArtifact(libs.plugins.kotlin.multiplatform))
  testImplementation(pluginArtifact(libs.plugins.kotlin.composeCompiler))
  testImplementation(pluginArtifact(libs.plugins.compose))
  testImplementation(pluginArtifact(libs.plugins.nucleus))
}

dokka {
  dokkaSourceSets {
    configureEach {
      perPackageOption {
        matchingRegex.set("""org\.maplibre\.compose\.gradle\.internal(\..*)?""")
        suppress.set(true)
      }
    }
  }
}

tasks.register("jvmTest") { dependsOn(tasks.test) }
