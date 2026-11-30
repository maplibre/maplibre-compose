plugins {
  id("module-conventions")
  id(libs.plugins.android.application.get().pluginId)
  id(libs.plugins.kotlin.composeCompiler.get().pluginId)
}

android {
  namespace = "org.maplibre.compose.demoapp.auto"
  compileSdk {
    version =
      release(libs.versions.android.compileSdk.get().toInt()) {
        minorApiLevel = libs.versions.android.compileSdkMinor.get().toInt()
      }
  }
  defaultConfig {
    applicationId = "org.maplibre.compose.demoapp.auto"
    minSdk = libs.versions.android.minSdk.get().toInt()
    targetSdk = libs.versions.android.targetSdk.get().toInt()
    ndk { abiFilters += listOf("armeabi-v7a", "arm64-v8a", "x86_64") }
    versionCode = 1
    versionName = project.version.toString()
    // opengl or vulkan: the render backend the app chooses at startup.
    buildConfigField(
      "String",
      "RENDER_BACKEND",
      "\"${providers.gradleProperty("maplibre.android.backend").getOrElse("opengl")}\"",
    )
  }
  buildFeatures { buildConfig = true }
  packaging { resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" } }
  buildTypes {
    getByName("release") {
      isMinifyEnabled = false
      signingConfig = signingConfigs.getByName("debug")
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }
}

kotlin {
  jvmToolchain(libs.versions.java.toolchain.get().toInt())
  compilerOptions { jvmTarget = project.getAndroidJvmTarget() }
}

dependencies {
  implementation(project(":demo-app:common"))
  implementation(libs.androidx.car.app)
  implementation(libs.androidx.car.appProjected)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.lifecycle.runtime)
  runtimeOnly(project(":lib:maplibre-compose-runtime-android"))
}
