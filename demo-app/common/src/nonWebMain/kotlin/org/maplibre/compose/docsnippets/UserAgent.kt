@file:Suppress("unused")

package org.maplibre.compose.docsnippets

import org.maplibre.compose.map.DefaultMapRuntime

// #region user-agent
fun identifyApp() {
  DefaultMapRuntime.configure { userAgent = "ExampleMaps/2.1 (maps@example.com)" }
}
// #endregion user-agent
