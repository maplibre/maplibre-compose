"""Unit tests for filter_baseline_profile.py."""

from __future__ import annotations

import tempfile
import unittest
from pathlib import Path

import filter_baseline_profile


class FilterBaselineProfileTest(unittest.TestCase):
    def test_filters_and_merges_flags(self) -> None:
        first = (
            "# comment\n"
            "Landroidx/compose/runtime/Composer;\n"
            "PLorg/maplibre/compose/demoapp/MainActivity;->onCreate()V\n"
            "PLorg/maplibre/compose/benchmark/BenchmarkDriver;->run()V\n"
            "PLorg/maplibre/compose/material3/ScaleBarKt;->ScaleBar()V\n"
            "PLorg/maplibre/compose/location/LocationState;->update()V\n"
            "Lorg/maplibre/compose/map/MapState;\n"
            "PLorg/maplibre/compose/map/MapState;->update()V\n"
            "HSLorg/maplibre/nativeffi/MapHandle;->render()V\n"
        )
        second = (
            "HSLorg/maplibre/compose/map/MapState;->update()V\n"
            "PLorg/maplibre/nativeffi/MapHandle;->render()V\n"
            "SPLorg/maplibre/compose/map/MapState;->close()V\n"
            "Lorg/maplibre/nativeffi/MapHandle;\n"
        )
        self.assertEqual(
            filter_baseline_profile.merge_profiles([first, second]),
            [
                "Lorg/maplibre/compose/map/MapState;",
                "HSPLorg/maplibre/compose/map/MapState;->close()V",
                "HSPLorg/maplibre/compose/map/MapState;->update()V",
                "Lorg/maplibre/nativeffi/MapHandle;",
                "HSPLorg/maplibre/nativeffi/MapHandle;->render()V",
            ],
        )

    def test_cli_rejects_empty_result(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            src = Path(tmp) / "in.txt"
            dst = Path(tmp) / "out.txt"
            src.write_text("Landroidx/core/app/ActivityCompat;\n", encoding="utf-8")
            self.assertEqual(
                filter_baseline_profile.main(["--output", str(dst), str(src)]),
                1,
            )
            self.assertFalse(dst.exists())


if __name__ == "__main__":
    unittest.main()
