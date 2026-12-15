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
      "Gradle plugin for modules that use MapLibre Compose. It builds a MapLibre plugin crate written in Rust for each target of a Kotlin module and packages it."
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

sourceSets.main { resources.srcDir(mlnRsRevisionResource) }

dependencies {
  compileOnly(gradleKotlinDsl())
  // An applying build brings its own Kotlin and Android Gradle plugins.
  compileOnly(
    libs.plugins.kotlin.multiplatform.map {
      "${it.pluginId}:${it.pluginId}.gradle.plugin:${it.version}"
    },
  )
  compileOnly(
    libs.plugins.android.application.map {
      "${it.pluginId}:${it.pluginId}.gradle.plugin:${it.version}"
    },
  )

  testImplementation(kotlin("test"))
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
