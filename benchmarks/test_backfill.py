import difflib
import json
import re
import tempfile
import unittest
from pathlib import Path
from unittest.mock import Mock, patch

from backfill import (
    HARNESS,
    ROOT,
    Android,
    Target,
    android_host,
    capture,
    classic_android_build,
    complete,
    desktop_host,
    ios_host,
    measure_one,
    ported_harness,
    record_output,
    settings,
    skipped,
)
from test_performance import write_run


class MeasureTest(unittest.TestCase):
    def test_a_run_that_never_finishes_is_measured_again(self):
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory) / "001"
            device = Mock(serial="phone")
            device.thermal.return_value = 0
            report = {"cpu_ms": 1}
            with (
                patch("backfill.WORK", Path(directory)),
                patch(
                    "backfill.capture",
                    side_effect=[TimeoutError("Benchmark did not finish"), report],
                ),
            ):
                self.assertEqual(measure_one(device, {}, output, {}), report)
            self.assertTrue((output / "accepted.json").exists())
            self.assertEqual(len(list(output.parent.glob("001-rejected-*"))), 1)

    def test_a_device_without_thermal_status_accepts_the_first_run(self):
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory) / "001"
            device = Mock(serial="desktop")
            device.thermal.return_value = None
            with (
                patch("backfill.WORK", Path(directory)),
                patch("backfill.capture", return_value={"cpu_ms": 1}),
            ):
                measure_one(device, {}, output, {})
            accepted = json.loads((output / "accepted.json").read_text())
            self.assertEqual(accepted, {"thermalStatusAfter": None})


class PublishTest(unittest.TestCase):
    def test_a_snapshot_may_leave_out_only_the_cases_its_device_skipped(self):
        manifest = {
            "plan": [
                {"case": "map-return", "kind": "compose"},
                {"case": "map-return", "kind": "classic"},
            ]
        }
        snapshot = {"cases": {"map-return": {"compose": {}}}}
        self.assertFalse(complete(manifest, snapshot))
        snapshot["skipped"] = [["map-return", "classic"]]
        self.assertTrue(complete(manifest, snapshot))


class ArchiveTest(unittest.TestCase):
    def test_skips_name_every_target_or_some_of_them(self):
        target = Target("v0.16.0", "ios", "metal")
        self.assertTrue(skipped("paint", target, {"paint"}))
        self.assertTrue(skipped("paint", target, {"paint@v0.16.0"}))
        self.assertTrue(skipped("paint", target, {"paint@ios"}))
        self.assertTrue(skipped("paint", target, {"paint@v0.16.0-ios-metal"}))
        self.assertFalse(skipped("paint", target, {"paint@android", "camera"}))


class RecordOutputTest(unittest.TestCase):
    def test_record_output_calls_the_harness_log_once(self):
        activities = (
            "demo-app/android/src/main/kotlin/org/maplibre/compose/demoapp/MainActivity.kt",
            "benchmarks/android/src/main/kotlin/org/maplibre/compose/benchmark/classic/MainActivity.kt",
        )
        with tempfile.TemporaryDirectory() as directory:
            checkout = Path(directory)
            for name in activities:
                path = checkout / name
                path.parent.mkdir(parents=True)
                path.write_text(
                    "class MainActivity {\n"
                    "  override fun onCreate(savedInstanceState: Bundle?) {\n"
                    "    super.onCreate(savedInstanceState)\n"
                    "  }\n"
                    "}\n"
                )
            record_output(checkout)
            record_output(checkout)
            for name in activities:
                text = (checkout / name).read_text()
                self.assertEqual(text.count("recordBenchmarkOutput(this)"), 1, name)


def release(directory, runtime_backends):
    """A checkout with the files the hosts read from a release."""
    checkout = Path(directory)
    for name in (
        "demo-app/android/build.gradle.kts",
        "demo-app/desktop-nucleus/build.gradle.kts",
        "demo-app/desktop-nucleus/src/main/kotlin/org/maplibre/compose/nucleus/Main.kt",
        "demo-app/ios/iosApp/iOSApp.swift",
        "gradle/libs.versions.toml",
    ):
        (checkout / name).parent.mkdir(parents=True, exist_ok=True)
        (checkout / name).write_text((ROOT / name).read_text())
    (checkout / "demo-app/ios/iosApp/CarPlaySceneDelegate.swift").write_text(
        "import CarPlay\n"
    )
    (checkout / "demo-app/common/src").mkdir(parents=True)
    if runtime_backends:
        enum = checkout / "lib/maplibre-compose/src/nonWebMain/kotlin/RenderBackend.kt"
        enum.parent.mkdir(parents=True)
        enum.write_text("public enum class RenderBackend {\n  Vulkan,\n}\n")
    else:
        (checkout / "lib/maplibre-compose-runtime-vulkan-android").mkdir(parents=True)
    return checkout


class HostTest(unittest.TestCase):
    def test_archived_animation_reads_the_durable_app_log(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory) / "run"
            log = write_run(
                root, workload="animation", implementation="classic-android"
            )
            (root / "app.log").write_text("")
            device = Android("phone", adb=["adb", "-s", "phone"])
            with (
                patch("backfill.runner.call", return_value=""),
                patch("backfill.runner.subprocess.Popen"),
                patch("backfill.runner.stop"),
                patch("backfill.runner.android_read", return_value=log.encode()),
            ):
                report = capture(
                    device,
                    json.dumps(
                        {"workload": "animation", "implementation": "classic-android"}
                    ),
                    root,
                    {"outputFile": "/app.log"},
                )
            self.assertIn("MAP_BENCHMARK DONE", (root / "app.log").read_text())
            self.assertAlmostEqual(report["map_drawing"]["fps"], 1 / 12.002)

    def assert_harness_compiles_alone(self, folder):
        harness = list(folder.glob("*.kt"))
        self.assertTrue(harness)
        for path in harness:
            text = path.read_text()
            self.assertNotRegex(text, r"\b(expect|actual) (fun|val|class)", path.name)
            # The host provides only the harness and the generated resource accessor.
            for name in re.findall(
                r"^import org\.maplibre\.compose\.demoapp\.(\S+)", text, re.MULTILINE
            ):
                self.assertRegex(name, r"^(benchmark\.|generated\.Res$)", path.name)

    def test_android_host_compiles_without_the_demo_app(self):
        with tempfile.TemporaryDirectory() as directory:
            checkout = release(directory, runtime_backends=False)
            android_host(checkout, "vulkan")
            app = checkout / "demo-app/android"
            folder = app / "src/main/kotlin/org/maplibre/compose/demoapp/benchmark"
            self.assert_harness_compiles_alone(folder)
            self.assertNotIn(":demo-app:common", (app / "build.gradle.kts").read_text())
            # The build packages one runtime, so the map starts with the default backend.
            self.assertIn(
                "RenderOptions.Standard", (folder / "BenchmarkBackend.kt").read_text()
            )

    def test_a_ref_that_selects_backends_at_runtime_pins_one(self):
        with tempfile.TemporaryDirectory() as directory:
            checkout = release(directory, runtime_backends=True)
            android_host(checkout, "vulkan")
            backend = (
                checkout / "demo-app/android/src/main/kotlin/org/maplibre/compose"
                "/demoapp/benchmark/BenchmarkBackend.kt"
            ).read_text()
            self.assertIn("renderBackend = RenderBackend.Vulkan", backend)

    def test_ios_host_replaces_the_demo_framework(self):
        with tempfile.TemporaryDirectory() as directory:
            checkout = release(directory, runtime_backends=True)
            ios_host(checkout, "metal")
            source = (
                checkout / "demo-app/common/src/iosMain/kotlin/org/maplibre/compose"
            )
            self.assert_harness_compiles_alone(source / "demoapp/benchmark")
            self.assertIn(
                "MAP_BENCHMARK",
                (source / "demoapp/benchmark/BenchmarkPlatform.kt").read_text(),
            )
            gradle = (checkout / "demo-app/common/build.gradle.kts").read_text()
            self.assertIn('baseName = "DemoApp"', gradle)
            swift = checkout / "demo-app/ios/iosApp"
            self.assertNotIn(
                "CarPlay", (swift / "CarPlaySceneDelegate.swift").read_text()
            )
            self.assertIn("MainViewController()", (swift / "iOSApp.swift").read_text())

    def nucleus_host(self, main=None):
        """The Main.kt and build file desktop_host writes, from [main] or this checkout's."""
        with tempfile.TemporaryDirectory() as directory:
            checkout = release(directory, runtime_backends=True)
            module = checkout / "demo-app/desktop-nucleus"
            path = module / "src/main/kotlin/org/maplibre/compose/nucleus/Main.kt"
            if main is not None:
                path.write_text(main)
            desktop_host(checkout, "vulkan")
            self.assert_harness_compiles_alone(
                checkout
                / "demo-app/common/src/jvmMain/kotlin/org/maplibre/compose/demoapp/benchmark"
            )
            self.assertTrue(
                (checkout / "benchmarks/desktop-launcher.gradle.kts").exists()
            )
            return path.read_text(), (module / "build.gradle.kts").read_text()

    def test_desktop_host_runs_the_harness_in_the_nucleus_host(self):
        main, gradle = self.nucleus_host()
        self.assertIn("fun main(args: Array<String>)", main)
        self.assertIn(
            "val host = rememberNucleusMapPresentationHost() ?: return@DecoratedWindow",
            main,
        )
        self.assertIn(
            "ProvideDesktopMapPresentationHost(host = host) { BenchmarkApp() }", main
        )
        self.assertIn("@OptIn(ExperimentalMaplibreComposeApi::class)", main)
        self.assertIn(
            "import org.maplibre.compose.ExperimentalMaplibreComposeApi", main
        )
        self.assertNotIn("DemoApp", main)
        self.assertEqual(gradle.count("desktop-launcher.gradle.kts"), 1)

    def test_desktop_host_keeps_an_older_release_window_and_host(self):
        # An older release's Nucleus demo, with its own presentation host in the module.
        main, gradle = self.nucleus_host(
            "import dev.nucleusframework.application.NucleusBackend\n"
            "import dev.nucleusframework.application.nucleusApplication\n"
            "import dev.nucleusframework.window.material.MaterialDecoratedWindow\n"
            "import org.maplibre.compose.demoapp.DemoApp\n"
            "import org.maplibre.compose.desktop.ProvideMapPresentationHost\n"
            "\n"
            "fun main() {\n"
            "  nucleusApplication(\n"
            "    backend = NucleusBackend.Tao,\n"
            "    enableSingleInstance = false,\n"
            "  ) {\n"
            "    MaterialDecoratedWindow(onCloseRequest = ::exitApplication) {\n"
            "      val host = rememberTaoComposeMapPresentationHost() ?: return@MaterialDecoratedWindow\n"
            "      ProvideMapPresentationHost(host = host) { DemoApp() }\n"
            "    }\n"
            "  }\n"
            "}\n"
        )
        self.assertIn("fun main() {", main)
        self.assertIn("import dev.nucleusframework.application.NucleusBackend", main)
        self.assertIn(
            "import dev.nucleusframework.window.material.MaterialDecoratedWindow", main
        )
        self.assertIn(
            "rememberTaoComposeMapPresentationHost() ?: return@MaterialDecoratedWindow",
            main,
        )
        self.assertIn(
            "ProvideMapPresentationHost(host = host) { BenchmarkApp() }", main
        )
        self.assertNotIn("DemoApp", main)
        self.assertIn(
            'apply(from = rootProject.file("benchmarks/desktop-launcher', gradle
        )


class ClassicAndroidBuildTest(unittest.TestCase):
    def test_older_releases_get_the_compile_sdk_dsl_they_support(self):
        with tempfile.TemporaryDirectory() as directory:
            checkout = Path(directory)
            path = checkout / "benchmarks/android/build.gradle.kts"
            path.parent.mkdir(parents=True)
            path.write_text((ROOT / "benchmarks/android/build.gradle.kts").read_text())
            classic_android_build(checkout)
            text = path.read_text()
            self.assertNotIn("compileSdkMinor", text)
            self.assertIn(
                "  compileSdk = libs.versions.android.compileSdk.get().toInt()\n"
                "\n  defaultConfig {",
                text,
            )
            self.assertIn('assets.srcDir("../build/fixtures")', text)


class SettingsTest(unittest.TestCase):
    def test_settings_keep_the_library_and_the_host_modules(self):
        with tempfile.TemporaryDirectory() as directory:
            checkout = Path(directory)
            (checkout / "settings.gradle.kts").write_text(
                'rootProject.name = "x"\n'
                'include(\n  ":",\n  ":demo-app:common",\n  ":lib",\n'
                '  ":lib:maplibre-compose",\n  ":tools:code-metrics",\n)\n'
            )
            settings(checkout, "desktop")
            modules = re.findall(
                r'"(:[^"]*)"', (checkout / "settings.gradle.kts").read_text()
            )
            self.assertEqual(
                modules,
                [
                    ":",
                    ":lib",
                    ":lib:maplibre-compose",
                    ":benchmarks:core",
                    ":demo-app:common",
                    ":demo-app:desktop-nucleus",
                ],
            )


class PortTest(unittest.TestCase):
    def port(self, directory, old, new):
        name = HARNESS.format("commonMain") + "/BenchmarkModels.kt"
        lines = (ROOT / name).read_text().splitlines(keepends=True)
        edited = [line.replace(old, new) for line in lines]
        ports = Path(directory) / "ports"
        ports.mkdir()
        (ports / "v0.16.0.patch").write_text(
            "".join(difflib.unified_diff(lines, edited, f"a/{name}", f"b/{name}"))
        )
        return ports, name

    def test_a_port_edits_the_harness_copy_only(self):
        with tempfile.TemporaryDirectory() as directory:
            ports, name = self.port(directory, "package", "package /* ported */")
            source = Path(directory) / "source"
            with patch("backfill.PORTS", ports):
                _, port = ported_harness("v0.16.0", source)
            self.assertIn("/* ported */", (source / name).read_text())
            self.assertNotIn("/* ported */", (ROOT / name).read_text())
            self.assertTrue((source / "benchmarks/core/build.gradle.kts").exists())
            self.assertIsNotNone(port)
            # Other refs have no port.
            with patch("backfill.PORTS", ports):
                _, port = ported_harness("v0.17.0", Path(directory) / "other")
            self.assertIsNone(port)

    def test_a_port_that_does_not_apply_stops_prepare(self):
        with tempfile.TemporaryDirectory() as directory:
            ports, _ = self.port(directory, "package", "package /* ported */")
            text = (ports / "v0.16.0.patch").read_text()
            (ports / "v0.16.0.patch").write_text(text.replace("-package", "-pkg"))
            with (
                patch("backfill.PORTS", ports),
                self.assertRaisesRegex(SystemExit, "does not apply"),
            ):
                ported_harness("v0.16.0", Path(directory) / "source")
