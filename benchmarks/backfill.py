"""Measure past versions with this checkout's benchmark harness.

Each target is a ref (a release tag or a commit), a platform (android, ios, or desktop), and
the render backend its device scope pins. Every action takes the same --platform and
--backend.

prepare: check out a ref under build/benchmarks/backfill/<ref>-<platform>-<backend> and
  overlay the harness and a small host app, keeping the ref's library sources and dependency
  versions. A port in benchmarks/ports/<ref>.patch is applied to the harness first. With
  --from-archive, apply an archived manifest's harness patch instead, to build the archived
  harness on another machine.
build: build the host apps there. Harness code that does not compile against the release's
  API is ported by hand in that checkout first.
archive: write a manifest for each prepared ref and, with --upload, merge them into the
  artifact archive in the bucket. Android APKs are uploaded; iOS and desktop apps are built
  on the machine that runs them, from the archived harness patch.
run: measure each archived ref's plan on one device. Android installs the archived (or, with
  --local, just-built) APKs; iOS and desktop run the apps built in the prepared checkouts.
  Finished runs are reused when a run is restarted.
publish: merge one device's finished results into the benchmarks page data.
"""

import argparse
import contextlib
import datetime
import hashlib
import json
import os
import platform as host
import re
import shutil
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request
from pathlib import Path
from typing import NamedTuple

import build_ios
import publish
import run as runner
from performance import analyze

ROOT = Path(__file__).resolve().parents[1]
WORK = ROOT / "build/benchmarks/backfill"
INDEX = "benchmarks/artifacts/index.json"
SCHEMA_VERSION = 3
# The render backends each platform's scopes can pin.
BACKENDS = {
    "android": ("vulkan", "opengl"),
    "ios": ("metal",),
    "desktop": ("metal", "vulkan", "opengl"),
}
# RenderBackend entries, for refs that choose the backend when the map starts.
BACKEND_NAMES = {"metal": "Metal", "vulkan": "Vulkan", "opengl": "OpenGl"}
# The apps each platform measures: the folder that builds the app, and its package.
APPS = {
    "android": {
        "compose": ("demo-app/android", runner.PACKAGE),
        "classic": ("benchmarks/android", runner.CLASSIC_PACKAGE),
    },
    "ios": {
        "compose": ("demo-app/ios", runner.PACKAGE),
        "classic": ("benchmarks/ios", runner.CLASSIC_PACKAGE),
    },
    "desktop": {"compose": ("demo-app/desktop-nucleus", None)},
}
# The Gradle modules a host build needs besides the library's.
MODULES = {
    "android": (":benchmarks:core", ":benchmarks:android", ":demo-app:android"),
    "ios": (":benchmarks:core", ":benchmarks:ios", ":demo-app:common"),
    "desktop": (":benchmarks:core", ":demo-app:common", ":demo-app:desktop-nucleus"),
}
HARNESS = "demo-app/common/src/{}/kotlin/org/maplibre/compose/demoapp/benchmark"
# Per-ref harness ports, <ref>.patch, applied before the harness is overlaid.
PORTS = ROOT / "benchmarks/ports"
# The demo source sets each platform compiles, which the host flattens into one.
SOURCE_SETS = {
    "android": ("commonMain", "nonWebMain", "androidJvmMain", "androidMain"),
    "ios": ("commonMain", "nonWebMain", "nonAndroidMain", "appleMain", "iosMain"),
    "desktop": (
        "commonMain",
        "nonWebMain",
        "nonAndroidMain",
        "androidJvmMain",
        "jvmMain",
    ),
}


class Target(NamedTuple):
    """A ref built for one platform and render backend."""

    ref: str
    platform: str
    backend: str

    @property
    def key(self):
        return f"{self.ref}-{self.platform}-{self.backend}"

    @property
    def checkout(self):
        return WORK / self.key

    @property
    def build_info(self):
        return WORK / f"{self.key}.json"


def git(*args, cwd=ROOT):
    return subprocess.check_output(
        ["git", *args], cwd=cwd, text=True, encoding="utf-8"
    ).strip()


def read(path):
    return path.read_text(encoding="utf-8")


def write(path, text):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text, encoding="utf-8", newline="\n")


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def resolve(ref):
    """The release tag [ref] names, or the 12-character commit it names.

    A name this checkout cannot resolve, such as a tag that was not fetched, is kept as is,
    so archived names still match.
    """
    if git("tag", "--list", ref) == ref:
        return ref
    try:
        return git(
            "rev-parse", "--verify", "--quiet", "--short=12", f"{ref}^{{commit}}"
        )
    except subprocess.CalledProcessError:
        return ref


def classic_version(platform, commit):
    """The newest stable classic SDK for [platform] published before [commit]."""
    date = datetime.datetime.fromisoformat(git("show", "-s", "--format=%cI", commit))
    published = json.loads(
        subprocess.check_output(
            [
                "gh",
                "release",
                "list",
                "--repo",
                "maplibre/maplibre-native",
                "--limit",
                "1000",
                "--json",
                "tagName,publishedAt,isPrerelease,isDraft",
            ],
            text=True,
        )
    )
    versions = []
    for release in published:
        match = re.fullmatch(rf"{platform}-v(\d+)\.(\d+)\.(\d+)", release["tagName"])
        at = datetime.datetime.fromisoformat(release["publishedAt"])
        if (
            match
            and not release["isPrerelease"]
            and not release["isDraft"]
            and at < date
        ):
            versions.append(tuple(int(part) for part in match.groups()))
    if not versions:
        raise SystemExit(f"No {platform} SDK release precedes {commit}; pass --classic")
    return ".".join(str(part) for part in max(versions))


def fixtures_hash():
    fixtures = hashlib.sha256()
    for name in ("benchmarks/fixtures/manifest.json", "benchmarks/prepare_fixtures.py"):
        fixtures.update((ROOT / name).read_bytes())
    return fixtures.hexdigest()[:12]


def clone(commit, checkout):
    subprocess.run(
        [
            "git",
            "clone",
            "--quiet",
            "--shared",
            "--no-checkout",
            "--config",
            "core.autocrlf=false",
            str(ROOT),
            str(checkout),
        ],
        check=True,
    )
    try:
        git("checkout", "--quiet", "--detach", commit, cwd=checkout)
    except subprocess.CalledProcessError:
        shutil.rmtree(checkout)
        raise


def copy_inputs(checkout):
    """Copy the untracked inputs a build reads: the fixtures and the Android SDK location."""
    fixtures = ROOT / "benchmarks/build/fixtures"
    if not fixtures.exists():
        raise SystemExit("Prepare the fixtures first: mise run deps:benchmarks")
    shutil.copytree(fixtures, checkout / "benchmarks/build/fixtures")
    if (ROOT / "local.properties").exists():
        shutil.copy(ROOT / "local.properties", checkout / "local.properties")


def harness_patch(checkout):
    """Everything the checkout changes in the ref, including new files."""
    git("add", "--intent-to-add", ".", cwd=checkout)
    diff = subprocess.check_output(["git", "diff", "--binary", "HEAD"], cwd=checkout)
    return diff.strip() + b"\n"


def selects_backend_at_runtime(checkout):
    """Whether the ref's library chooses the render backend through RenderOptions.

    Earlier releases package one backend's runtime, chosen when the app is built.
    """
    return any(
        re.search(r"^public enum class RenderBackend\b", read(path), re.MULTILINE)
        for path in (checkout / "lib/maplibre-compose/src").glob("*Main/**/*.kt")
    )


def prepare(target, classic):
    checkout = target.checkout
    if checkout.exists():
        raise SystemExit(f"{checkout} exists; delete it to prepare again")
    if git("status", "--porcelain", "--", "benchmarks", "demo-app"):
        raise SystemExit("Commit the harness first; the manifests name its commit")
    commit = git("rev-parse", f"{target.ref}^{{commit}}")
    if target.platform in publish.CLASSIC and not classic:
        classic = classic_version(target.platform, commit)
        print(f"Classic {target.platform} SDK {classic}", flush=True)
    with tempfile.TemporaryDirectory() as directory:
        source, port = ported_harness(target.ref, Path(directory))
        clone(commit, checkout)
        overlay(target, checkout, classic, commit, source, port)
    print(
        f"Prepared {checkout}. Build it, and port harness code that does not compile."
    )


def ported_harness(ref, directory):
    """This checkout's harness with the ref's port applied, and the port's hash.

    A port in benchmarks/ports/<ref>.patch is a diff of the harness sources (the demo's
    benchmark folders and benchmarks/core) that reaches each operation through the ref's API.
    """
    for folder in [ROOT / "benchmarks/core", *ROOT.glob(HARNESS.format("*"))]:
        shutil.copytree(
            folder,
            directory / folder.relative_to(ROOT),
            ignore=shutil.ignore_patterns("build"),
        )
    port = PORTS / f"{ref}.patch"
    if not port.exists():
        return directory, None
    result = subprocess.run(
        ["git", "apply", "--verbose", str(port)],
        cwd=directory,
        capture_output=True,
        text=True,
        check=False,
    )
    if result.returncode:
        raise SystemExit(f"{port} does not apply to the harness:\n{result.stderr}")
    print(f"Applied {port.name}", flush=True)
    return directory, sha256(port.read_bytes())


def overlay(target, checkout, classic, commit, source, port):
    """Overlay the harness from [source] and the host app onto the checkout of [commit]."""
    shutil.rmtree(checkout / "benchmarks/core", ignore_errors=True)
    shutil.copytree(source / "benchmarks/core", checkout / "benchmarks/core")
    if classic:
        name = f"benchmarks/{target.platform}"
        shutil.rmtree(checkout / name, ignore_errors=True)
        shutil.copytree(
            ROOT / name, checkout / name, ignore=shutil.ignore_patterns("build")
        )
    copy_inputs(checkout)
    versions = catalog(checkout, target.platform, classic)
    if target.platform == "android" and "android-compileSdkMinor" not in versions:
        classic_android_build(checkout)
    settings(checkout, target.platform)
    write(checkout / "build.gradle.kts", 'plugins { id("module-conventions") }\n')
    if target.platform != "ios":
        # The release's build reads this to package one backend's runtime, and the classic
        # Android app reads it to choose its SDK artifact.
        properties = checkout / "gradle.properties"
        write(
            properties,
            read(properties).rstrip("\n")
            + "\n\n# The render backend the benchmark backfill measures.\n"
            + f"maplibre.{target.platform}.backend={target.backend}\n",
        )

    build = {
        "commit": commit,
        # The harness is not the release's, so the build is dirty by construction.
        "dirty": True,
        "fixtures": fixtures_hash(),
        "dependency_versions": {
            **({f"classic_{target.platform}": classic} if classic else {}),
            "native_ffi": versions["maplibre-nativeFfi"],
            "compose": versions["gradle-compose"],
            "kotlin": versions["gradle-kotlin"],
        },
        "backfill": {
            "release": target.ref,
            "platform": target.platform,
            "backend": target.backend,
            "harnessCommit": git("rev-parse", "HEAD"),
            **({"harnessPort": port} if port else {}),
            "libraryTree": git("rev-parse", f"{commit}:lib"),
        },
    }
    core(checkout, target.platform, build)
    HOSTS[target.platform](checkout, target.backend, source)
    if target.platform == "android":
        record_output(checkout)
    write(target.build_info, json.dumps(build, indent=2) + "\n")


def prepare_from_archive(target, url):
    """Prepare [target] from its archived harness patch, to build the archived harness here."""
    found = archived([target.ref], target.platform, target.backend, False, url)
    if not found:
        raise SystemExit(f"The archive has no {target.key}")
    target, _, manifest = found[0]
    checkout = target.checkout
    if checkout.exists():
        raise SystemExit(f"{checkout} exists; delete it to prepare again")
    if fixtures_hash() != manifest["build"]["fixtures"]:
        raise SystemExit(
            "This checkout pins other fixtures than the archive; check out "
            f"{manifest['build']['backfill']['harnessCommit']}"
        )
    patch = cached(manifest["harness"], WORK / "cache" / target.key / "harness.patch")
    try:
        clone(manifest["build"]["commit"], checkout)
    except subprocess.CalledProcessError as error:
        raise SystemExit(
            f"Fetch {manifest['build']['commit']} first: git fetch origin --tags"
        ) from error
    subprocess.run(["git", "apply", str(patch)], cwd=checkout, check=True)
    copy_inputs(checkout)
    write(target.build_info, json.dumps(manifest["build"], indent=2) + "\n")
    print(f"Prepared {checkout} from the archive. Build it.")


def catalog(checkout, platform, classic):
    """Pin the classic SDK in the checkout's version catalog and return its versions.

    The classic SDK is a benchmark-only dependency; its Maven coordinates come from this
    checkout, since they have changed across SDK releases.
    """
    path = checkout / "gradle/libs.versions.toml"
    text = read(path)
    if platform == "android":
        text = re.sub(
            r"^maplibre-android(OpenGl|Vulkan)? = .*\n", "", text, flags=re.MULTILINE
        )
        libraries = "".join(
            re.findall(
                r"^maplibre-android(?:OpenGl|Vulkan) = .*\n",
                read(ROOT / "gradle/libs.versions.toml"),
                re.MULTILINE,
            )
        )
        text = text.replace(
            "[versions]\n", f'[versions]\nmaplibre-android = "{classic}"\n', 1
        ).replace("[libraries]\n", "[libraries]\n" + libraries, 1)
    elif platform == "ios":
        text = re.sub(r"^maplibre-ios = .*\n", "", text, flags=re.MULTILINE)
        text = text.replace(
            "[versions]\n", f'[versions]\nmaplibre-ios = "{classic}"\n', 1
        )
    write(path, text)
    return dict(re.findall(r'^([\w-]+) = "([^"]+)"$', text, re.MULTILINE))


def classic_android_build(checkout):
    """Write the classic app's build in the Android Gradle plugin DSL of older releases."""
    path = checkout / "benchmarks/android/build.gradle.kts"
    text = re.sub(
        r"^  compileSdk \{\n.*?\n  \}\n",
        "  compileSdk = libs.versions.android.compileSdk.get().toInt()\n",
        read(path),
        count=1,
        flags=re.MULTILINE | re.DOTALL,
    )
    write(path, text.replace(".assets.directories.add(", ".assets.srcDir("))


def settings(checkout, platform):
    """Include the library's modules and the platform's host modules only."""
    path = checkout / "settings.gradle.kts"
    head, _, rest = read(path).partition("\ninclude(")
    modules = [
        module
        for module in re.findall(r'"(:[^"]*)"', rest.split(")")[0])
        if module in (":", ":lib") or module.startswith(":lib:")
    ]
    included = ", ".join(f'"{module}"' for module in [*modules, *MODULES[platform]])
    write(path, head + f"\ninclude({included})\n")


def core(checkout, platform, build):
    """Build the harness core for [platform] with constant build information.

    The generated build info needs this checkout's buildSrc; releases get a constant.
    """
    core = checkout / "benchmarks/core"
    shutil.rmtree(core / "src/commonTest")
    write(
        core
        / "src/commonMain/kotlin/org/maplibre/compose/benchmark/BenchmarkBuildInfo.kt",
        "package org.maplibre.compose.benchmark\n\n"
        f"internal const val BenchmarkBuildInfo = {json.dumps(json.dumps(build))}\n",
    )
    plugins = "  id(libs.plugins.kotlin.multiplatform.get().pluginId)\n"
    if platform == "android":
        plugins = (
            '  id("android-library-conventions")\n'
            + plugins
            + "  id(libs.plugins.android.library.get().pluginId)\n"
        )
    targets = {
        "android": '  android { namespace = "org.maplibre.compose.benchmark" }\n',
        "ios": "  iosArm64()\n  iosSimulatorArm64()\n",
        "desktop": "  jvm { compilerOptions { jvmTarget = project.getDesktopJvmTarget() } }\n",
    }[platform]
    write(
        core / "build.gradle.kts",
        f"""plugins {{
  id("module-conventions")
{plugins}  id(libs.plugins.kotlin.serialization.get().pluginId)
}}

kotlin {{
  jvmToolchain(libs.versions.java.toolchain.get().toInt())
{targets}  sourceSets.commonMain.dependencies {{
    api(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
  }}
}}
""",
    )


def harness(folder, checkout, platform, backend, source):
    """Write the harness into [folder] as one source set, with the render options to measure.

    Expect declarations and their actuals become plain declarations.
    """
    names = set()
    for source_set in SOURCE_SETS[platform]:
        directory = source / HARNESS.format(source_set)
        for path in sorted(directory.glob("*.kt")) if directory.exists() else []:
            assert path.name not in names, path
            names.add(path.name)
            text = re.sub(
                r"(?:@Composable\s+)?internal expect [^\n]*\n", "", read(path)
            )
            write(folder / path.name, text.replace("internal actual ", "internal "))
    if selects_backend_at_runtime(checkout):
        options = (
            "import org.maplibre.compose.map.RenderBackend\n"
            "import org.maplibre.compose.map.RenderOptions\n\n"
            "/** The measured render backend, chosen when the map starts. */\n"
            "internal val benchmarkRenderOptions: RenderOptions = "
            f"RenderOptions {{ renderBackend = RenderBackend.{BACKEND_NAMES[backend]} }}\n"
        )
    else:
        options = (
            "import org.maplibre.compose.map.RenderOptions\n\n"
            "/** The build packages only the measured backend's runtime. */\n"
            "internal val benchmarkRenderOptions: RenderOptions = RenderOptions.Standard\n"
        )
    write(
        folder / "BenchmarkBackend.kt",
        "package org.maplibre.compose.demoapp.benchmark\n\n" + options,
    )


def android_host(checkout, backend, source=ROOT):
    """Replace the release's demo app with an app that only runs the Compose harness."""
    if not selects_backend_at_runtime(checkout):
        module = f"lib/maplibre-compose-runtime-{backend}-android"
        if not (checkout / module).exists():
            raise SystemExit(f"The release has no {module}")
    app = checkout / "demo-app/android"
    gradle = read(app / "build.gradle.kts")
    shutil.rmtree(app)
    gradle = re.sub(r"^.*[sS]creenshot.*\n", "", gradle, flags=re.MULTILINE)
    gradle = gradle.replace(
        '  implementation(project(":demo-app:common"))\n',
        """  implementation(project(":lib:maplibre-compose"))
  implementation(project(":benchmarks:core"))
  implementation(libs.jetbrains.compose.foundation)
  implementation(libs.jetbrains.compose.material3)
  implementation(libs.kotlinx.serialization.json)
  implementation(libs.kotlinx.io.core)
""",
    ).replace(
        "  packaging {",
        '  sourceSets["main"].assets.srcDir("../../benchmarks/build/fixtures")\n  packaging {',
    )
    write(app / "build.gradle.kts", gradle)
    write(
        app / "src/main/AndroidManifest.xml",
        """<manifest xmlns:android="http://schemas.android.com/apk/res/android">
  <uses-permission android:name="android.permission.INTERNET" />
  <application android:label="Release benchmarks" android:theme="@android:style/Theme.Material.Light.NoActionBar">
    <profileable android:shell="true" />
    <activity android:name=".MainActivity" android:exported="true" />
  </application>
</manifest>
""",
    )
    kotlin = app / "src/main/kotlin/org/maplibre/compose/demoapp"
    write(
        kotlin / "MainActivity.kt",
        """package org.maplibre.compose.demoapp

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import org.maplibre.compose.benchmark.BenchmarkConfig
import org.maplibre.compose.demoapp.benchmark.BenchmarkRun
import org.maplibre.compose.demoapp.benchmark.benchmarkRenderOptions
import org.maplibre.compose.demoapp.generated.Res

class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    Res.context = applicationContext
    val config = checkNotNull(BenchmarkConfig.parse(intent.getStringExtra("benchmark")))
    setContent { BenchmarkRun(config, benchmarkRenderOptions) }
  }
}
""",
    )
    # The harness reads fixtures through the demo's generated resources; serve them from assets.
    write(
        kotlin / "generated/Res.kt",
        """package org.maplibre.compose.demoapp.generated

import android.content.Context

internal object Res {
  lateinit var context: Context

  fun readBytes(path: String): ByteArray =
    context.assets.open(path.removePrefix("files/")).use { it.readBytes() }

  fun getUri(path: String): String = "asset://" + path.removePrefix("files/")
}
""",
    )
    harness(kotlin / "benchmark", checkout, "android", backend, source)


def common_host(checkout, platform, backend, source):
    """Replace the demo's shared module with one that holds only the harness.

    It keeps the module's path and framework name, so the release's app projects build it,
    and serves the fixtures through Compose resources as the demo does.
    """
    common = checkout / "demo-app/common"
    shutil.rmtree(common)
    source_set = {"ios": "iosMain", "desktop": "jvmMain"}[platform]
    benchmark = (
        common / "src" / source_set / "kotlin/org/maplibre/compose/demoapp/benchmark"
    )
    harness(benchmark, checkout, platform, backend, source)
    write(
        benchmark / "BenchmarkApp.kt",
        """package org.maplibre.compose.demoapp.benchmark

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect

/** Runs the benchmark that MAP_BENCHMARK configures, with the measured render backend. */
@Composable
fun BenchmarkApp() {
  val config = benchmarkLaunchConfig()
  if (config == null) {
    LaunchedEffect(Unit) { println("MAP_BENCHMARK ERROR MAP_BENCHMARK is not set") }
    return
  }
  BenchmarkRun(config, benchmarkRenderOptions)
}
""",
    )
    if platform == "ios":
        targets = """  listOf(iosArm64(), iosSimulatorArm64()).forEach {
    it.binaries.framework {
      baseName = "DemoApp"
      isStatic = true
    }
  }
"""
        dependencies = ""
    else:
        targets = (
            "  jvm { compilerOptions { jvmTarget = project.getDesktopJvmTarget() } }\n"
        )
        desktop = (
            "libs.jetbrains.compose.desktop"
            if re.search(
                r"^jetbrains-compose-desktop = ",
                read(checkout / "gradle/libs.versions.toml"),
                re.MULTILINE,
            )
            else "compose.desktop.currentOs"
        )
        dependencies = f"""    jvmMain.dependencies {{
      implementation({desktop})
      implementation(libs.kotlinx.coroutines.swing)
    }}
"""
    write(
        common / "build.gradle.kts",
        f"""plugins {{
  id("module-conventions")
  id(libs.plugins.kotlin.multiplatform.get().pluginId)
  id(libs.plugins.kotlin.composeCompiler.get().pluginId)
  id(libs.plugins.compose.get().pluginId)
}}

kotlin {{
  jvmToolchain(libs.versions.java.toolchain.get().toInt())
{targets}
  sourceSets {{
    commonMain.dependencies {{
      implementation(project(":lib:maplibre-compose"))
      implementation(project(":benchmarks:core"))
      implementation(libs.jetbrains.compose.foundation)
      implementation(libs.jetbrains.compose.runtime)
      implementation(libs.jetbrains.compose.ui)
      implementation(libs.jetbrains.compose.components.resources)
      implementation(libs.kotlinx.serialization.json)
      implementation(libs.kotlinx.io.core)
    }}
{dependencies}  }}
}}

val benchmarkResources =
  tasks.register<Sync>("benchmarkResources") {{
    from(rootProject.layout.projectDirectory.dir("benchmarks/build/fixtures")) {{ into("files") }}
    into(layout.buildDirectory.dir("generated/benchmarkResources"))
  }}

compose.resources {{
  packageOfResClass = "org.maplibre.compose.demoapp.generated"
  customDirectory(
    sourceSetName = "commonMain",
    directoryProvider = layout.dir(benchmarkResources.map {{ it.destinationDir }}),
  )
}}
""",
    )
    return common


def ios_host(checkout, backend, source=ROOT):
    """Build the release's iOS app around a framework that only runs the Compose harness."""
    common = common_host(checkout, "ios", backend, source)
    write(
        common
        / "src/iosMain/kotlin/org/maplibre/compose/demoapp/MainViewController.kt",
        """package org.maplibre.compose.demoapp

import androidx.compose.ui.window.ComposeUIViewController
import org.maplibre.compose.demoapp.benchmark.BenchmarkApp
import platform.UIKit.UIViewController

@Suppress("unused", "FunctionName") // called in Swift
fun MainViewController(): UIViewController = ComposeUIViewController { BenchmarkApp() }
""",
    )
    sources = checkout / "demo-app/ios/iosApp"
    # Other scenes, such as CarPlay, call demo code the host does not have.
    for path in sources.glob("*.swift"):
        write(path, "// The benchmark host has only the main scene.\n")
    write(
        sources / "iOSApp.swift",
        """import DemoApp
import SwiftUI
import UIKit

struct MainView: UIViewControllerRepresentable {
  func makeUIViewController(context _: Context) -> UIViewController {
    MainViewControllerKt.MainViewController()
  }

  func updateUIViewController(_: UIViewController, context _: Context) {}
}

@main
struct iOSApp: App {
  var body: some Scene {
    WindowGroup {
      MainView().ignoresSafeArea(edges: .all)
    }
  }
}
""",
    )


# The window size the desktop benchmarks measure in, as the Nucleus demo opens by default.
DESKTOP_WINDOW = "DpSize(960.dp, 640.dp)"


def desktop_host(checkout, backend, source=ROOT):
    """Build the release's Nucleus desktop host with a window that only runs the Compose harness.

    Every supported release has the Nucleus demo, but its presentation host, window API, and
    packaging changed across them, so the host reuses the release's and launches through the
    script that benchmarks/desktop-launcher.gradle.kts writes from its `run` task.
    """
    common_host(checkout, "desktop", backend, source)
    module = checkout / "demo-app/desktop-nucleus"
    path = module / "src/main/kotlin/org/maplibre/compose/nucleus/Main.kt"
    main = read(path)
    imports = {
        match[2]: match[1]
        for match in re.finditer(r"^import ([\w.]+\.(\w+))$", main, re.MULTILINE)
    }
    application = re.search(r"nucleusApplication\((.*?)\)\s*\{", main, re.DOTALL)
    window = re.search(r"\b(\w*DecoratedWindow)\(", main)
    remember = re.search(r"\b(remember\w*MapPresentationHost)\(\)", main)
    provide = re.search(r"\b(Provide\w*MapPresentationHost)\(", main)
    opt_in = re.search(r"^(@OptIn\(.*\))$", main, re.MULTILINE)
    if not (application and window and remember and provide):
        raise SystemExit("Write the desktop host's Main.kt by hand")
    window_name = window[1]
    annotation = f"{opt_in[1]}\n" if opt_in else ""
    # Newer releases pass the launch arguments on to Nucleus.
    parameters = "args: Array<String>" if re.search(r"\bargs\b", application[1]) else ""
    body = f"""{annotation}fun main({parameters}) {{
  nucleusApplication({application[1]}) {{
    {window_name}(
      onCloseRequest = ::exitApplication,
      title = "Release benchmarks",
      state = rememberWindowState(size = {DESKTOP_WINDOW}),
    ) {{
      val host = {remember[1]}() ?: return@{window_name}
      {provide[1]}(host = host) {{ BenchmarkApp() }}
    }}
  }}
}}
"""
    needed = {
        "DpSize": "androidx.compose.ui.unit.DpSize",
        "dp": "androidx.compose.ui.unit.dp",
        "rememberWindowState": "androidx.compose.ui.window.rememberWindowState",
        "BenchmarkApp": "org.maplibre.compose.demoapp.benchmark.BenchmarkApp",
    }
    # The release's imports for every other name the host uses, such as its window, its
    # presentation host, and Nucleus' backend choice.
    for name in set(re.findall(r"\b\w+\b", body)) - needed.keys():
        if name in imports:
            needed[name] = imports[name]
    header = "".join(f"import {name}\n" for name in sorted(needed.values()))
    # Flattening the harness's expect declarations leaves Compose inferring BenchmarkRun as a
    # MapLibre composable, which the Nucleus window's UI content reports as a mismatch.
    suppress = '@file:Suppress("COMPOSE_APPLIER_CALL_MISMATCH")\n\n'
    write(path, f"{suppress}package org.maplibre.compose.nucleus\n\n{header}\n{body}")
    gradle = module / "build.gradle.kts"
    launcher = "benchmarks/desktop-launcher.gradle.kts"
    if launcher not in read(gradle):
        write(
            gradle,
            read(gradle)
            + "\n// The desktop benchmarks launch this host through its benchmarkLauncher task.\n"
            + f'apply(from = rootProject.file("{launcher}"))\n',
        )
    write(checkout / launcher, read(ROOT / launcher))


HOSTS = {"android": android_host, "ios": ios_host, "desktop": desktop_host}


def record_output(checkout):
    """Tee the benchmark log to a file; logd can drop lines in the end-of-run burst.

    The harness in this checkout provides recordBenchmarkOutput, but a release's activities do
    not call it.
    """
    for name in (
        "demo-app/android/src/main/kotlin/org/maplibre/compose/demoapp/MainActivity.kt",
        "benchmarks/android/src/main/kotlin/org/maplibre/compose/benchmark/classic/MainActivity.kt",
    ):
        path = checkout / name
        text = read(path)
        if "recordBenchmarkOutput" in text:
            continue
        call = "super.onCreate(savedInstanceState)"
        assert text.count(call) == 1, name
        write(
            path,
            text.replace(
                call,
                call
                + "\n    org.maplibre.compose.benchmark.recordBenchmarkOutput(this)",
            ),
        )


def gradle(checkout, task):
    wrapper = "gradlew.bat" if os.name == "nt" else "gradlew"
    subprocess.run([str(checkout / wrapper), task], cwd=checkout, check=True)


def build(target):
    checkout = target.checkout
    if not target.build_info.exists():
        raise SystemExit(f"Prepare {target.key} first")
    if target.platform == "android":
        for folder, _ in APPS["android"].values():
            gradle(checkout, f":{folder.replace('/', ':')}:assembleRelease")
    elif target.platform == "ios":
        build_ios.build(checkout, device=True)
    else:
        gradle(checkout, ":demo-app:desktop-nucleus:benchmarkLauncher")


def app_path(target, kind):
    """The app [target]'s checkout builds for [kind]."""
    folder = target.checkout / APPS[target.platform][kind][0]
    if target.platform == "android":
        return folder / "build/outputs/apk/release/android-release.apk"
    if target.platform == "ios":
        name = "maplibre-compose-demo" if kind == "compose" else "ClassicBenchmark"
        return folder / f"build/DerivedData/Build/Products/Release-iphoneos/{name}.app"
    return target.checkout / runner.desktop_launcher(APPS["desktop"][kind][0])


def archive(names, platform, backend, skip, store, url):
    """Write manifests for [names] and, with a store, merge them into the archive."""
    folder = WORK / "archive"
    objects = []

    def artifact(path, name, content_type):
        data = path.read_bytes()
        key = f"benchmarks/artifacts/sha256/{sha256(data)}/{name}"
        objects.append((path, key, content_type))
        return {"url": url + key, "sha256": sha256(data), "bytes": len(data)}

    entries = []
    for name in names:
        target = Target(resolve(name), platform, backend)
        checkout = target.checkout
        if not target.build_info.exists():
            raise SystemExit(f"Prepare {target.key} first")
        build_info = json.loads(read(target.build_info))
        if git("status", "--porcelain", "--", "lib", cwd=checkout):
            raise SystemExit(f"{target.key}: the release's library sources changed")
        patch = folder / f"{target.key}.patch"
        patch.parent.mkdir(parents=True, exist_ok=True)
        patch.write_bytes(harness_patch(checkout))
        apps = {}
        for kind, (_, package) in APPS[platform].items():
            if platform == "android":
                apps[kind] = artifact(
                    app_path(target, kind),
                    f"{kind}.apk",
                    "application/vnd.android.package-archive",
                ) | {"package": package, "outputFile": runner.android_log_file(package)}
            elif platform == "ios":
                apps[kind] = {"bundleId": package}
            else:
                apps[kind] = {}
        manifest = {
            "schemaVersion": SCHEMA_VERSION,
            "platform": platform,
            "backend": backend,
            "build": build_info,
            "apps": apps,
            "harness": artifact(patch, "harness.patch", "text/plain"),
            "casesMeta": publish.cases_meta(),
            "plan": [
                {"case": case, "kind": kind, "config": json.loads(config)}
                for case, kind, config in publish.plan(platform)
                if not skipped(case, target, skip)
            ],
        }
        path = folder / f"{target.key}.json"
        write(path, json.dumps(manifest, indent=2) + "\n")
        entries.append(
            {
                "release": target.ref,
                "commit": build_info["commit"],
                "platform": platform,
                "backend": backend,
                "manifest": artifact(path, "manifest.json", "application/json"),
            }
        )
    index = {"schemaVersion": SCHEMA_VERSION, "artifacts": entries}
    if store:
        # Keep the other targets; an index of another schema is replaced.
        published = fetch_json(url + INDEX)
        if published and published.get("schemaVersion") == SCHEMA_VERSION:
            replaced = {(e["release"], e["platform"], e["backend"]) for e in entries}
            index["artifacts"] = [
                e
                for e in published["artifacts"]
                if (e["release"], e["platform"], e["backend"]) not in replaced
            ] + entries
    write(folder / "index.json", json.dumps(index, indent=2) + "\n")
    if not store:
        return
    for path, key, content_type in objects:
        if fetch_hash(url + key) != sha256(path.read_bytes()):
            print(f"Uploading {key}", flush=True)
            store.put(key, path, content_type, immutable=True)
    store.put(INDEX, folder / "index.json", "application/json", immutable=False)


def skipped(case, target, skip):
    """Whether [skip] names [case] for every target, or for [target]'s ref, platform, or key."""
    selectors = ("", f"@{target.ref}", f"@{target.platform}", f"@{target.key}")
    return any(case + selector in skip for selector in selectors)


class Bucket(publish.Bucket):
    def put(self, key, path, content_type, immutable):
        cache = (
            "public, max-age=31536000, immutable" if immutable else "public, max-age=60"
        )
        subprocess.run(
            [
                "wrangler",
                "r2",
                "object",
                "put",
                f"{self.name}/{key}",
                "--remote",
                f"--file={path}",
                f"--content-type={content_type}",
                f"--cache-control={cache}",
            ],
            check=True,
            stdout=subprocess.DEVNULL,
        )


def download(url):
    # Cloudflare's bot protection rejects Python's default user agent; the query skips its cache.
    request = urllib.request.Request(
        f"{url}?t={time.time_ns()}", headers={"User-Agent": "maplibre-compose-metrics"}
    )
    with urllib.request.urlopen(request, timeout=300) as response:
        return response.read()


def fetch(url):
    try:
        return download(url)
    except urllib.error.HTTPError as error:
        if error.code == 404:
            return None
        raise


def fetch_hash(url):
    data = fetch(url)
    return None if data is None else sha256(data)


def fetch_json(url):
    data = fetch(url)
    return None if data is None else json.loads(data)


def archived(names, platform, backend, local, url):
    """(target, manifest hash, manifest) for each archived ref in [names], or every one.

    The manifest hash identifies the apps and harness patch, so runs of a rebuilt archive never
    reuse earlier captures.
    """
    names = [resolve(name) for name in names or []]
    if local:
        result = []
        for name in names:
            target = Target(name, platform, backend)
            data = (WORK / "archive" / f"{target.key}.json").read_bytes()
            result.append((target, sha256(data), json.loads(data)))
        return result
    index = json.loads(download(url + INDEX))
    if index.get("schemaVersion") != SCHEMA_VERSION:
        raise SystemExit("The published archive has another schema; archive again")
    result = []
    for entry in index["artifacts"]:
        target = Target(entry["release"], entry["platform"], entry["backend"])
        if (target.platform, target.backend) != (platform, backend):
            continue
        if names and target.ref not in names:
            continue
        manifest = json.loads(
            cached(
                entry["manifest"], WORK / "cache" / target.key / "manifest.json"
            ).read_bytes()
        )
        result.append((target, entry["manifest"]["sha256"], manifest))
    return result


def apps(target, manifest, local):
    """The app each kind runs: an archived or just-built APK, or the checkout's own build."""
    if target.platform == "android":
        result = {}
        for kind, record in manifest["apps"].items():
            if local:
                path = app_path(target, kind)
                if sha256(path.read_bytes()) != record["sha256"]:
                    raise SystemExit(f"{path} was rebuilt; archive {target.ref} again")
            else:
                path = cached(record, WORK / "cache" / target.key / f"{kind}.apk")
            result[kind] = path
        return result
    if sha256(harness_patch(target.checkout)) != manifest["harness"]["sha256"]:
        raise SystemExit(
            f"{target.checkout} differs from the archived harness; archive it again, "
            "or prepare it again with --from-archive"
        )
    result = {kind: app_path(target, kind) for kind in manifest["apps"]}
    for path in result.values():
        if not path.exists():
            raise SystemExit(f"{path} is missing; build {target.ref} first")
    return result


def cached(record, path):
    if not path.exists() or sha256(path.read_bytes()) != record["sha256"]:
        data = download(record["url"])
        if sha256(data) != record["sha256"]:
            raise SystemExit(f"{record['url']} does not match its manifest")
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(data)
    return path


class Android:
    def __init__(self, serial, adb=None):
        if adb is None:
            sdk = subprocess.check_output(
                [str(ROOT / ".mise/bin/android-sdk-root")], text=True
            )
            adb = [str(Path(sdk.strip()) / "platform-tools/adb"), "-s", serial]
        self.adb = adb
        self.serial = serial

    def __call__(self, *args, check=True):
        result = subprocess.run(
            [*self.adb, *args], capture_output=True, text=True, check=False
        )
        if check and result.returncode:
            raise RuntimeError(f"adb {' '.join(args)}: {result.stderr.strip()}")
        return result.stdout.strip()

    @contextlib.contextmanager
    def session(self):
        awake = self("shell", "settings", "get", "global", "stay_on_while_plugged_in")
        try:
            self("shell", "settings", "put", "global", "stay_on_while_plugged_in", "7")
            self("shell", "input", "keyevent", "KEYCODE_WAKEUP")
            # A swipe lock screen would cover the app; a secure one needs a person.
            self("shell", "wm", "dismiss-keyguard")
            yield
        finally:
            self(
                "shell", "settings", "put", "global", "stay_on_while_plugged_in", awake
            )

    def install(self, manifest, paths):
        for kind, path in paths.items():
            package = manifest["apps"][kind]["package"]
            runner.android_install(self.adb, path, package)
            runner.android_compile(self.adb, path, package)

    def capture(self, config, output, app):
        runner.android_capture(self.adb, config, output, app["outputFile"])

    def thermal(self):
        report = self("shell", "dumpsys", "thermalservice")
        return int(re.search(r"^Thermal Status: (\d+)$", report, re.MULTILINE)[1])

    def cool(self):
        deadline = time.monotonic() + 1800
        while self.thermal() != 0:
            if time.monotonic() > deadline:
                raise RuntimeError("The device did not cool down in 30 minutes")
            print(f"[{self.serial}] waiting for thermal status 0", flush=True)
            time.sleep(30)

    def info(self):
        return {
            key: self("shell", "getprop", key)
            for key in ("ro.product.model", "ro.build.fingerprint")
        }


class Ios:
    """A physical iPhone. It reports no thermal status, so runs are not gated on one."""

    def __init__(self, serial):
        self.serial = serial

    def session(self):
        return contextlib.nullcontext()

    def install(self, manifest, paths):
        for path in paths.values():
            runner.call(
                "xcrun",
                "devicectl",
                "device",
                "install",
                "app",
                "--device",
                self.serial,
                str(path),
            )

    def capture(self, config, output, app):
        context = argparse.Namespace(device=self.serial, config=config, simulator=False)
        runner.ios(context, output)

    def thermal(self):
        return None

    def cool(self):
        pass

    def info(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "device.json"
            runner.call(
                "xcrun",
                "devicectl",
                "device",
                "info",
                "details",
                "--device",
                self.serial,
                "--json-output",
                str(path),
            )
            details = json.loads(path.read_text())["result"]
        hardware = details["hardwareProperties"]
        device = details["deviceProperties"]
        return {
            "model": hardware.get("marketingName"),
            "productType": hardware.get("productType"),
            "osVersion": device.get("osVersionNumber"),
            "osBuild": device.get("osBuildUpdate"),
        }


class Desktop:
    """This computer. It reports no thermal status, so runs are not gated on one."""

    serial = "desktop"

    def session(self):
        return contextlib.nullcontext()

    def install(self, manifest, paths):
        pass

    def capture(self, config, output, app):
        runner.desktop(argparse.Namespace(config=config, app=app["path"]), output)

    def thermal(self):
        return None

    def cool(self):
        pass

    def info(self):
        return {
            "system": host.platform(),
            "machine": host.machine(),
            "processor": host.processor(),
        }


def connect(platform, serial):
    if platform == "android":
        return Android(serial)
    if platform == "ios":
        return Ios(serial)
    return Desktop()


def capture(device, config, output, app):
    device.capture(config, output, app)
    return analyze(output)


def measure(args):
    device = connect(args.platform, args.device)
    folder = WORK / "results" / args.scope
    repeat = 1 if args.smoke else args.repeat
    with device.session():
        for target, archive_id, manifest in archived(
            args.release, args.platform, args.backend, args.local, args.url
        ):
            paths = apps(target, manifest, args.local)
            device.install(manifest, paths)
            left_out = sorted(
                [e["case"], e["kind"]]
                for e in manifest["plan"]
                if f"{e['case']}/{e['kind']}" in (args.skip or [])
            )
            plan = [
                e
                for e in manifest["plan"]
                if (not args.case or e["case"] in args.case)
                and [e["case"], e["kind"]] not in left_out
            ]
            cases = {}
            for name in dict.fromkeys(entry["case"] for entry in plan):
                entries = [entry for entry in plan if entry["case"] == name]
                reports = {entry["kind"]: [] for entry in entries}
                for repetition in range(repeat):
                    # Alternate which implementation runs first.
                    for entry in entries[:: 1 if repetition % 2 == 0 else -1]:
                        kind = entry["kind"]
                        config = entry["config"] | (
                            {"durationMs": 3000} if args.smoke else {}
                        )
                        output = (
                            folder
                            / ("smoke" if args.smoke else "runs")
                            / f"{target.ref}-{archive_id[:12]}"
                            / name
                            / kind
                            / f"{repetition + 1:03d}"
                        )
                        app = manifest["apps"][kind] | {"path": str(paths[kind])}
                        reports[kind].append(measure_one(device, config, output, app))
                for entry in entries:
                    runs = reports[entry["kind"]]
                    for report in runs:
                        if report["build"] != manifest["build"]:
                            raise SystemExit(
                                f"{target.ref} {name}: the installed app is another build"
                            )
                    cases.setdefault(name, {})[entry["kind"]] = {
                        "implementation": entry["config"]["implementation"],
                        "config": runs[0]["config"],
                        "viewport": runs[0]["viewport"],
                        "build": runs[0]["build"],
                        "metrics": publish.summarize(runs),
                        "runs": runs,
                    }
            if args.smoke or args.case:
                print(publish.table(cases), flush=True)
                continue
            snapshot = {
                "commit": manifest["build"]["commit"],
                "scope": args.scope,
                "platform": args.platform,
                "backend": manifest["backend"],
                "device": args.label,
                "deviceInfo": device.info(),
                "measuredAt": datetime.datetime.now(datetime.UTC).isoformat(
                    timespec="seconds"
                ),
                "backfill": manifest["build"]["backfill"] | {"archive": archive_id},
                **({"skipped": left_out} if left_out else {}),
                "cases": cases,
            }
            write(folder / f"{target.ref}.json", json.dumps(snapshot, indent=2) + "\n")
            print(publish.table(cases), flush=True)
            print(f"[{args.scope}] finished {target.ref}", flush=True)


def complete(manifest, snapshot):
    """Whether [snapshot] measured every planned case except those the device skipped."""
    left_out = {tuple(entry) for entry in snapshot.get("skipped", [])}
    expected = {(e["case"], e["kind"]) for e in manifest["plan"]} - left_out
    measured = {
        (name, kind) for name, case in snapshot["cases"].items() for kind in case
    }
    return measured == expected


def measure_one(device, config, output, app):
    """One capture, retried up to three times.

    On Android, a capture counts only while the device reports no thermal throttling.
    """
    done = output / "accepted.json"
    if done.exists():
        return analyze(output)
    for _ in range(3):
        device.cool()
        if output.exists():
            output.rename(output.with_name(f"{output.name}-rejected-{time.time_ns()}"))
        output.mkdir(parents=True)
        print(f"[{device.serial}] {output.relative_to(WORK)}", flush=True)
        try:
            report = capture(
                device, json.dumps(config, separators=(",", ":")), output, app
            )
        except (
            RuntimeError,
            TimeoutError,
            ValueError,
            subprocess.CalledProcessError,
        ) as error:
            print(f"[{device.serial}] failed: {error}", flush=True)
            continue
        status = device.thermal()
        if status in (None, 0):
            write(done, json.dumps({"thermalStatusAfter": status}) + "\n")
            return report
        print(
            f"[{device.serial}] throttled during the run; measuring again", flush=True
        )
    raise SystemExit(f"{output} failed three times")


def publish_results(args, store):
    """Merge each finished snapshot for one device into the page data."""
    folder = WORK / "results" / args.scope
    scope = {
        "id": args.scope,
        "label": args.label,
        "platform": args.platform,
        "backend": args.backend,
    }
    for target, archive_id, manifest in archived(
        args.release, args.platform, args.backend, False, args.url
    ):
        snapshot = json.loads(read(folder / f"{target.ref}.json"))
        if snapshot["backfill"].get("archive") != archive_id:
            raise SystemExit(f"{target.ref}: the results measured another archive")
        if not complete(manifest, snapshot) or snapshot["device"] != args.label:
            raise SystemExit(
                f"{target.ref}: the results are incomplete or for another label"
            )
        commit = snapshot["commit"]
        info = {
            "commit": commit,
            "date": git("show", "-s", "--format=%cI", commit),
            "title": git("show", "-s", "--format=%s", commit),
            "tags": [],
        }
        publish.sync(store, snapshot, scope, manifest["casesMeta"], info)
        print(f"Published {target.ref} for {args.scope}", flush=True)


def main():
    parser = argparse.ArgumentParser(
        description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter
    )
    parser.add_argument("--bucket", help="R2 bucket for archive --upload and publish")
    parser.add_argument(
        "--url", required=True, help="The bucket's public URL, ending in a slash"
    )
    target = argparse.ArgumentParser(add_help=False)
    target.add_argument("--platform", required=True, choices=sorted(BACKENDS))
    target.add_argument(
        "--backend",
        required=True,
        choices=runner.BACKENDS,
        help="The render backend the device scope pins",
    )
    actions = parser.add_subparsers(dest="action", required=True)
    command = actions.add_parser("prepare", parents=[target])
    command.add_argument("ref", help="A release tag or a commit")
    command.add_argument(
        "--classic",
        help="Classic SDK version; defaults to the newest stable one before the ref",
    )
    command.add_argument(
        "--from-archive",
        action="store_true",
        help="Apply the archived harness patch, to build it on this machine",
    )
    command = actions.add_parser("build", parents=[target])
    command.add_argument("ref")
    command = actions.add_parser("archive", parents=[target])
    command.add_argument("refs", nargs="+")
    command.add_argument(
        "--skip",
        action="append",
        default=[],
        help="A case the refs cannot run, or CASE@REF, CASE@PLATFORM, or "
        "CASE@REF-PLATFORM-BACKEND for some of them",
    )
    command.add_argument(
        "--upload",
        action="store_true",
        help="Merge the manifests into the bucket's archive, replacing these targets",
    )
    for name in ("run", "publish"):
        command = actions.add_parser(name, parents=[target])
        command.add_argument(
            "--scope",
            required=True,
            help="Device id ending in the backend, such as pixel-8-vulkan",
        )
        command.add_argument(
            "--label", required=True, help="Device name shown on the page"
        )
        command.add_argument(
            "--release", action="append", help="Only this ref; repeatable"
        )
    command = actions.choices["run"]
    command.add_argument(
        "--device", help="adb serial, or physical iPhone identifier; not for desktop"
    )
    command.add_argument("--repeat", type=int, default=3)
    command.add_argument(
        "--case",
        action="append",
        help="Only this case; nothing is saved for publishing",
    )
    command.add_argument(
        "--skip",
        action="append",
        metavar="CASE/KIND",
        help="Leave out a case that fails on this device, such as map-return/classic",
    )
    command.add_argument(
        "--smoke", action="store_true", help="One 3-second run of each case"
    )
    command.add_argument(
        "--local",
        action="store_true",
        help="Use the manifests (and Android APKs) built here before upload",
    )
    actions.choices["publish"].add_argument("--dry-run", action="store_true")
    args = parser.parse_args()
    if args.backend not in BACKENDS[args.platform]:
        parser.error(
            f"{args.platform} measures {', '.join(BACKENDS[args.platform])}, not {args.backend}"
        )
    if args.action in ("run", "publish") and not re.fullmatch(
        rf"[a-z0-9]+(-[a-z0-9]+)*-{args.backend}", args.scope
    ):
        parser.error(f"--scope must be lowercase words ending in -{args.backend}")
    if args.action == "prepare":
        target = Target(resolve(args.ref), args.platform, args.backend)
        if args.from_archive:
            prepare_from_archive(target, args.url)
        else:
            prepare(target, args.classic)
    elif args.action == "build":
        build(Target(resolve(args.ref), args.platform, args.backend))
    elif args.action == "archive":
        store = Bucket(args.bucket, args.url, False) if args.upload else None
        archive(args.refs, args.platform, args.backend, set(args.skip), store, args.url)
    elif args.action == "run":
        if args.local and not args.release:
            parser.error("--local needs --release")
        if args.platform != "desktop" and not args.device:
            parser.error(f"{args.platform} needs --device")
        measure(args)
    else:
        publish_results(args, Bucket(args.bucket, args.url, args.dry_run))


if __name__ == "__main__":
    sys.exit(main())
