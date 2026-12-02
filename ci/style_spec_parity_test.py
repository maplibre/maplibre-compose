"""Model tests for the style-spec catalog."""

from __future__ import annotations

import pathlib
import tempfile
import unittest

from ci.style_spec_parity import (
    Pins,
    Version,
    audit,
    scan_layers,
    scan_root_objects,
    scan_sources,
)


def _spec(
    *,
    layer: str = "fill",
    kind: str = "paint",
    name: str = "fill-opacity",
    transition: bool = False,
) -> dict:
    entry: dict = {}
    if transition:
        entry["transition"] = True
    return {
        "layer": {"type": {"values": {layer: {}}}},
        "source": [],
        f"{kind}_{layer}": {name: entry},
    }


_LAYERS_DIR = "lib/maplibre-compose/src/commonMain/kotlin/org/maplibre/compose/layers/"


def _write(root: pathlib.Path, relative: str, text: str) -> None:
    path = root / relative
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text)


def _layer_file(
    root: pathlib.Path,
    source_set: str,
    filename: str,
    layer_type: str,
    writes: str,
) -> None:
    _write(
        root,
        f"lib/maplibre-compose/src/{source_set}/kotlin/org/maplibre/compose/layers/{filename}",
        f'@Composable fun Demo() {{ Layer(id = "test", type = "{layer_type}") {{\n'
        f"  {writes}\n"
        f"}} }}\n",
    )


class VersionTest(unittest.TestCase):
    def test_parses_dotted_releases(self) -> None:
        self.assertEqual(str(Version.parse("6.2.0")), "6.2.0")
        self.assertEqual(str(Version.parse("0.10.0")), "0.10.0")
        self.assertEqual(str(Version.parse("5.20")), "5.20.0")

    def test_rejects_issue_urls(self) -> None:
        self.assertIsNone(
            Version.parse("https://github.com/maplibre/maplibre-native/issues/4298")
        )
        self.assertIsNone(Version.parse("not-a-version"))

    def test_orders_releases(self) -> None:
        self.assertTrue(Version.parse("6.2.0") <= Version.parse("6.2.0"))
        self.assertTrue(Version.parse("6.1.9") <= Version.parse("6.2.0"))
        self.assertFalse(Version.parse("6.3.0") <= Version.parse("6.2.0"))


class RootObjectTest(unittest.TestCase):
    def test_a_missing_root_property_is_an_error(self) -> None:
        spec = _spec()
        spec["sky"] = {
            "sky-color": {},
            "fog-color": {},
        }
        with tempfile.TemporaryDirectory() as tmp:
            root = pathlib.Path(tmp)
            _layer_file(root, "commonMain", "FillLayer.kt", "fill", "")
            _write(
                root,
                "lib/maplibre-compose/src/commonMain/kotlin/org/maplibre/compose/style/Sky.kt",
                'putExpression("sky-color", skyColor)\nputExpression("haze", haze)\n',
            )
            self.assertEqual(scan_root_objects(root), {"sky": {"sky-color", "haze"}})
            report = audit(spec, root, Pins())
        self.assertTrue(any("sky: missing fog-color" in line for line in report.errors))
        self.assertTrue(
            any("sky: unexpected extra haze" in line for line in report.errors)
        )


class AuditTest(unittest.TestCase):
    def test_a_missing_spec_property_is_reported(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = pathlib.Path(tmp)
            _layer_file(root, "commonMain", "FillLayer.kt", "fill", "")
            report = audit(_spec(), root, Pins())
        self.assertTrue(
            any(
                line.endswith("fill paint fill-opacity missing")
                for line in report.errors
            )
        )

    def test_paint_versus_layout_is_a_mismatch(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = pathlib.Path(tmp)
            _layer_file(
                root,
                "commonMain",
                "FillLayer.kt",
                "fill",
                'layout("fill-opacity", value)',
            )
            report = audit(_spec(), root, Pins())
        self.assertTrue(
            any("written as layout, spec says paint" in line for line in report.errors)
        )

    def test_a_source_in_common_main_satisfies_audit(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = pathlib.Path(tmp)
            _write(
                root,
                "lib/maplibre-compose/src/commonMain/kotlin/org/maplibre/compose/"
                "sources/GeoJsonSource.kt",
                'internal class GeoJsonSource { init { put("type", "geojson") } }\n',
            )
            found = scan_sources(root)
        self.assertEqual(found, {"geojson"})

    def test_named_type_and_shared_declarations(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = pathlib.Path(tmp)
            _write(
                root,
                _LAYERS_DIR + "FillLayer.kt",
                "@Composable fun FillLayer() { Layer(\n"
                '  type = "fill",\n'
                ') { paint("fill-opacity", opacity) } }\n',
            )
            _write(
                root,
                _LAYERS_DIR + "Layer.kt",
                'fun commonProperties() { layout("visibility", visibility) }\n',
            )
            api = scan_layers(root)
        self.assertEqual(api.types, {"fill"})
        self.assertIn(("fill", "paint", "fill-opacity"), api.writes)
        self.assertIn(("fill", "layout", "visibility"), api.writes)


class TransitionTest(unittest.TestCase):
    def test_a_transitionable_property_needs_a_transition_write(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = pathlib.Path(tmp)
            _layer_file(
                root,
                "commonMain",
                "FillLayer.kt",
                "fill",
                'paint("fill-opacity", value)',
            )
            report = audit(_spec(transition=True), root, Pins())
        self.assertTrue(
            any("fill-opacity-transition missing" in line for line in report.errors)
        )

    def test_a_transition_write_satisfies_the_audit(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = pathlib.Path(tmp)
            _layer_file(
                root,
                "commonMain",
                "FillLayer.kt",
                "fill",
                'paint("fill-opacity", value)\n'
                '  paintTransition("fill-opacity", options)',
            )
            report = audit(_spec(transition=True), root, Pins())
        self.assertEqual(report.errors, [])

    def test_a_transition_the_spec_does_not_allow_is_extra(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = pathlib.Path(tmp)
            _layer_file(
                root,
                "commonMain",
                "FillLayer.kt",
                "fill",
                'paint("fill-opacity", value)\n'
                '  paintTransition("fill-opacity", options)',
            )
            report = audit(_spec(), root, Pins())
        self.assertTrue(
            any("unexpected extra transitions" in line for line in report.errors)
        )

    def test_an_aliased_transition_is_audited_under_the_written_name(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = pathlib.Path(tmp)
            _layer_file(
                root,
                "commonMain",
                "RasterLayer.kt",
                "raster",
                'paint("raster-resampling", value)\n'
                '  paintTransition("raster-resampling", options)',
            )
            report = audit(
                _spec(layer="raster", name="resampling", transition=True),
                root,
                Pins(),
            )
        self.assertEqual(report.errors, [])

    def test_a_transition_write_is_not_the_property_write(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = pathlib.Path(tmp)
            _layer_file(
                root,
                "commonMain",
                "FillLayer.kt",
                "fill",
                'paintTransition("fill-opacity", options)',
            )
            report = audit(_spec(transition=True), root, Pins())
        self.assertTrue(
            any("fill paint fill-opacity missing" in line for line in report.errors)
        )


if __name__ == "__main__":
    unittest.main()
