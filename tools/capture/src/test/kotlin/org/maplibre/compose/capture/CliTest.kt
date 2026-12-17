package org.maplibre.compose.capture

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import java.nio.file.Files
import kotlin.io.path.Path
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import org.maplibre.compose.capture.shots.allReels
import org.maplibre.compose.style.BaseStyle

class CliTest {
  private val sampleReel =
    Reel(
      name = "sample",
      output = OutputSpec(size = DpSize(960.dp, 540.dp), density = 2f, fps = 60),
      shots =
        listOf(
          Shot(
            name = "first",
            baseStyle = BaseStyle.Empty,
            camera = parseCamera("2/0/0").asTrack(),
            duration = 4.seconds,
            stills = listOf(Still("first-still", at = 2.0)),
          ),
          Shot(
            name = "second",
            baseStyle = BaseStyle.Empty,
            camera = parseCamera("5/10/20").asTrack(),
            duration = 2.seconds,
          ),
        ),
    )

  @Test
  fun parses_reel_preview_and_shot_selection() {
    val cmd =
      assertIs<Command.RenderReel>(
        parseCommand(listOf("sample", "--shot", "first", "--preview"), listOf(sampleReel)),
      )
    assertEquals(listOf("first"), cmd.selectedShots.map { it.name })
    assertTrue(cmd.preview)
    assertEquals(1f, cmd.output.density)
    assertEquals(15, cmd.output.fps)
    assertEquals(Path("build/capture/sample-preview"), cmd.directory)
  }

  @Test
  fun parses_standalone_shot_by_name() {
    val cmd =
      assertIs<Command.RenderReel>(
        parseCommand(listOf("second", "--stills-only"), listOf(sampleReel)),
      )
    assertEquals(listOf("second"), cmd.selectedShots.map { it.name })
    assertEquals(RenderSelection(video = false, stills = true), cmd.selection)
  }

  @Test
  fun parses_ad_hoc_style_still_from_url_and_local_file() {
    val urlCmd =
      assertIs<Command.RenderStyleStill>(
        parseCommand(
          listOf(
            "--style",
            "https://example.com/style.json",
            "--camera",
            "12/45.99/7.70/215/76",
            "--projection=globe",
            "--transparent",
          ),
          listOf(sampleReel),
        ),
      )
    assertEquals(BaseStyle.Uri("https://example.com/style.json"), urlCmd.shot.baseStyle)
    assertTrue(urlCmd.shot.transparent)

    val tempStyle = Files.createTempFile("capture-style-", ".json")
    try {
      tempStyle.writeText("""{"version":8,"sources":{},"layers":[]}""")
      val fileCmd =
        assertIs<Command.RenderStyleStill>(
          parseCommand(
            listOf("--style", tempStyle.toString(), "--camera", "3/0/0"),
            listOf(sampleReel),
          ),
        )
      assertIs<BaseStyle.Json>(fileCmd.shot.baseStyle)
    } finally {
      Files.deleteIfExists(tempStyle)
    }
  }

  @Test
  fun rejects_malformed_flags_and_incompatible_modes() {
    assertFailsWith<IllegalArgumentException> { Arguments(listOf("--preview=false")) }
    assertFailsWith<IllegalArgumentException> { Arguments(listOf("--fps=", "--preview")) }
    assertFailsWith<IllegalArgumentException> {
      parseCommand(listOf("sample", "--stills-only", "--no-stills"), listOf(sampleReel))
    }
    assertFailsWith<IllegalArgumentException> {
      parseCommand(
        listOf("--style", "liberty", "--camera", "2/0/0", "--preview"),
        listOf(sampleReel),
      )
    }
    assertFailsWith<IllegalArgumentException> {
      parseCommand(listOf("sample", "--camera", "2/0/0"), listOf(sampleReel))
    }
  }

  @Test
  fun registered_reels_pass_validation() {
    assertTrue(allReels().isNotEmpty())
  }

  @Test
  fun validates_crf_and_transition_durations() {
    assertFailsWith<IllegalArgumentException> { OutputSpec(crf = -1) }
    assertFailsWith<IllegalArgumentException> { OutputSpec(crf = 52) }
    assertFailsWith<IllegalArgumentException> { Transition.Dissolve(0.seconds) }
    assertFailsWith<IllegalArgumentException> { Transition.Dissolve((-1).seconds) }
  }
}
