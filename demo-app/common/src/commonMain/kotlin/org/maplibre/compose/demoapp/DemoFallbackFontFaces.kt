package org.maplibre.compose.demoapp

import org.maplibre.compose.style.FontFace

/**
 * Fallback font faces for the demo app's map runtime. On native platforms the engine uses the
 * device's system fonts; in the browser it needs explicit font files to shape complex scripts.
 */
internal expect fun demoFallbackFontFaces(): List<FontFace>
