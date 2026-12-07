import dev.detekt.gradle.Detekt
import kotlinx.library.watchdog.WatchdogChecks
import kotlinx.library.watchdog.WatchdogSeverity
import org.jetbrains.kotlin.gradle.dsl.KotlinBaseExtension
import org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation

plugins {
  id("module-conventions")
  id("dev.detekt")
  id("org.jetbrains.dokka")
  id("org.jetbrains.kotlin.library.api-watchdog")
  id("maven-publish")
}

detekt {
  buildUponDefaultConfig = false
  config.setFrom(rootProject.file(".config/detekt.yml"))
}

tasks.withType<Detekt>().configureEach {
  exclude { it.file.invariantSeparatorsPath.contains("/build/generated/") }
}

// Type-resolution tasks cover common, JVM, Android, and shared non-web sources; source-set tasks
// cover Apple and Web sources without requiring Xcode or native compilation on Linux CI.
val detektMainTaskNames =
  setOf(
    "detektMain",
    "detektMainJvm",
    "detektMainAndroid",
    "detektAppleMainSourceSet",
    "detektIosMainSourceSet",
    "detektIosArm64MainSourceSet",
    "detektIosSimulatorArm64MainSourceSet",
    "detektMacosMainSourceSet",
    "detektMacosArm64MainSourceSet",
    "detektNativeMainSourceSet",
    "detektWebMainSourceSet",
    "detektJsMainSourceSet",
    "detektWasmJsMainSourceSet",
  )

tasks.register("lintDetekt") {
  group = "verification"
  description = "Run Detekt across main sources of this published library."
  dependsOn(tasks.matching { it.name in detektMainTaskNames })
}

dependencies {
  detektPlugins(catalogLibrary("composeRules-detekt"))
}

listOf("org.jetbrains.kotlin.jvm", "org.jetbrains.kotlin.multiplatform").forEach { pluginId ->
  pluginManager.withPlugin(pluginId) {
    extensions.configure<KotlinBaseExtension> {
      explicitApi()
      jvmToolchain(catalogVersionInt("java-toolchain"))

      @OptIn(ExperimentalAbiValidation::class)
      abiValidation {
        keepLocallyUnsupportedTargets.set(false)
        filters { exclude { byNames.add("**.ComposableSingletons**") } }
      }
    }
  }
}

apiWatchdog {
  // Section 1: Java callers are not supported.
  javaInterop { enabled.set(false) }

  // Explicit departures in docs/src/content/docs/api-guidelines.md.
  dataClassPublicApi.set(WatchdogSeverity.NONE)
  exhaustivePublicApi.set(WatchdogSeverity.NONE)
  statefulClassWithoutEquals.set(WatchdogSeverity.NONE)
  statefulClassWithoutHashCode.set(WatchdogSeverity.NONE)
  // Section 3 allows clear Boolean parameters (such as Compose flags and const(Boolean)).
  booleanParameterPublicApi.set(WatchdogSeverity.NONE)

  // Mutable DSL builders are transient configuration scopes, not inspectable state holders.
  ignore(
    WatchdogChecks.STATEFUL_CLASS_WITHOUT_TO_STRING,
    whenAnnotatedWith =
      listOf(
        "org.maplibre.compose.map.MapOptionsDsl",
        "org.maplibre.compose.layer.MapLayerDsl",
        "org.maplibre.compose.interaction.MapInteractionDsl",
      ),
  )

  statefulClassWithoutToString.set(WatchdogSeverity.ERROR)
  mutableCollectionPublicApi.set(WatchdogSeverity.ERROR)
  pairOrTriplePublicApi.set(WatchdogSeverity.ERROR)
  inconsistentParameterOrderInOverloads.set(WatchdogSeverity.ERROR)
  requiredParameterAfterOptional.set(WatchdogSeverity.ERROR)
  nullableBooleanPublicApi.set(WatchdogSeverity.ERROR)
  openApiWithoutSubclassOptIn.set(WatchdogSeverity.ERROR)
  undocumentedPublicApi.set(WatchdogSeverity.ERROR)
  inlineFunctionWithLogic.set(WatchdogSeverity.ERROR)
  functionTypeAliasPublicApi.set(WatchdogSeverity.ERROR)
  subclassOptInWithoutMarkers.set(WatchdogSeverity.ERROR)
  dslMarkerNoopTarget.set(WatchdogSeverity.ERROR)
  dslMarkerWithoutExplicitTargets.set(WatchdogSeverity.ERROR)
  dslMarkerNoopTypePosition.set(WatchdogSeverity.ERROR)
  publicTypesMustBeTransitiveDependencies.set(true)
}

dokka {
  val isMacOs = System.getProperty("os.name").startsWith("Mac", ignoreCase = true)
  dokkaSourceSets {
    configureEach {
      // Apple native targets are disabled on non-macOS hosts
      // (kotlin.native.enableKlibsCrossCompilation=false), leaving their source sets without a
      // compile classpath for Dokka.
      if (
        !isMacOs &&
          (name.startsWith("apple") ||
            name.startsWith("ios") ||
            name.startsWith("macos") ||
            name == "nativeMain")
      ) {
        suppress.set(true)
      }
      includes.from("MODULE.md")
      sourceLink {
        // Dokka appends the source path with a leading slash.
        val sourceRef = providers.gradleProperty("maplibreSourceRef").get()
        remoteUrl("https://github.com/maplibre/maplibre-compose/tree/$sourceRef")
        localDirectory.set(rootDir)
      }
      externalDocumentationLinks {
        create("spatial-k") { url("https://maplibre.org/spatial-k/api/") }
        create("maplibre-native") {
          url("https://maplibre.org/maplibre-native/android/api/")
          packageListUrl(
            "https://maplibre.org/maplibre-native/android/api/-map-libre%20-native%20-android/package-list",
          )
        }
      }
    }
  }
}
