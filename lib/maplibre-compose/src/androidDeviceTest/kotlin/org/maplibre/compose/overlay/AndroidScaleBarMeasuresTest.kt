package org.maplibre.compose.overlay

import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.sargunv.regionalpreferences.MeasurementSystem
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Assume.assumeTrue

@OptIn(ExperimentalTestApi::class)
class AndroidScaleBarMeasuresTest {
  @Test
  fun followsTheLocaleTheAppProvidesWhileComposed() = runComposeUiTest {
    assumeTrue("ICU measurement systems need API 28", Build.VERSION.SDK_INT >= 28)
    var locale by mutableStateOf(Locale.US)
    var measurementSystem: MeasurementSystem? = null
    setContent {
      val configuration =
        Configuration(LocalConfiguration.current).apply { setLocales(LocaleList(locale)) }
      CompositionLocalProvider(LocalConfiguration provides configuration) {
        measurementSystem = systemMeasurementSystem()
      }
    }

    waitForIdle()
    assertEquals(MeasurementSystem.Us, measurementSystem)

    locale = Locale.GERMANY
    waitForIdle()
    assertEquals(MeasurementSystem.Metric, measurementSystem)
  }
}
