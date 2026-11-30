package org.maplibre.compose.demoapp.wear

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import org.maplibre.compose.demoapp.renderOptionsWithBackend

class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    // The backend extra overrides the one the APK was built with.
    val backend = intent.getStringExtra("backend") ?: BuildConfig.RENDER_BACKEND
    setContent { WearDemoApp(renderOptionsWithBackend(backend)) }
  }
}
