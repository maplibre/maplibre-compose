"""Run a workload, save its logs and measurements, and optionally repeat it."""

import argparse
import functools
import http.server
import json
import os
import shlex
import subprocess
import threading
import time
from pathlib import Path
from typing import ClassVar

from config import CASES, canonical_config
from performance import analyze

ROOT = Path(__file__).resolve().parent
PACKAGE = "org.maplibre.compose.demoapp"
CLASSIC_PACKAGE = "org.maplibre.compose.benchmark.classic"
BACKENDS = ("metal", "vulkan", "opengl")


def app_package(config):
    return (
        CLASSIC_PACKAGE
        if json.loads(config)["implementation"].startswith("classic-")
        else PACKAGE
    )


def validate_platform(platform, config):
    parsed = json.loads(config)
    if parsed.get("workload") == "runtime-startup" and platform == "web":
        raise ValueError("runtime-startup requires MapLibre Native")
    implementation = parsed["implementation"]
    for target in ("android", "ios"):
        if implementation == f"classic-{target}" and platform != target:
            raise ValueError(f"classic-{target} requires the {target} runner")


def android_apk(config):
    folder = "benchmarks" if app_package(config) == CLASSIC_PACKAGE else "demo-app"
    return f"{folder}/android/build/outputs/apk/release/android-release.apk"


def ios_app(config, simulator):
    classic = app_package(config) == CLASSIC_PACKAGE
    folder = "benchmarks/ios" if classic else "demo-app/ios"
    name = "ClassicBenchmark" if classic else "maplibre-compose-demo"
    sdk = "iphonesimulator" if simulator else "iphoneos"
    return f"{folder}/build/DerivedData/Build/Products/Release-{sdk}/{name}.app"


def desktop_launcher(folder="demo-app/desktop-nucleus"):
    """The script that `benchmarkLauncher` writes to start the desktop app in [folder]."""
    name = "launch.cmd" if os.name == "nt" else "launch"
    return f"{folder}/build/benchmark/{name}"


def backend_args(backend):
    """The launch arguments that pin the demo's render backend, as DemoLaunch reads them."""
    return [f"--backend={backend}"] if backend else []


def ios_launch_args(device, config, simulator, backend=None):
    package = app_package(config)
    if simulator:
        return [
            "xcrun",
            "simctl",
            "launch",
            "--terminate-running-process",
            "--console",
            device,
            package,
            *backend_args(backend),
        ]
    return [
        "xcrun",
        "devicectl",
        "device",
        "process",
        "launch",
        "--device",
        device,
        "--terminate-existing",
        "--console",
        "--environment-variables",
        json.dumps({"MAP_BENCHMARK": config}),
        package,
        *backend_args(backend),
    ]


def call(*command):
    return subprocess.check_output(command, text=True).strip()


def wait_for(path, process=None, poll=None, crash_log=None):
    """Wait for [path] to report a finished run, watching [crash_log] for a crash."""
    deadline = time.monotonic() + 120
    while time.monotonic() < deadline:
        if poll is not None:
            poll()
        logs = path.read_text(errors="replace")
        if "MAP_BENCHMARK ERROR" in logs or "FATAL EXCEPTION" in logs:
            raise RuntimeError(f"Benchmark failed; inspect {path}")
        if crash_log is not None and "FATAL EXCEPTION" in crash_log.read_text(
            errors="replace"
        ):
            raise RuntimeError(f"Benchmark failed; inspect {crash_log}")
        if "MAP_BENCHMARK DONE" in logs:
            return
        if process is not None and process.poll() is not None:
            raise RuntimeError(
                f"App exited before completing the benchmark; inspect {path}"
            )
        time.sleep(0.1)
    raise TimeoutError(f"Benchmark did not finish; inspect {path}")


def stop(process):
    if process.poll() is None:
        process.terminate()
        try:
            process.wait(timeout=5)
        except subprocess.TimeoutExpired:
            process.kill()
            process.wait()


def stop_desktop(process):
    """Stop the desktop app [process] started; on Windows its JVM outlives the launch.cmd."""
    if os.name != "nt" or process.poll() is not None:
        stop(process)
        return
    subprocess.run(
        ["taskkill", "/T", "/F", "/PID", str(process.pid)],
        capture_output=True,
        check=False,
    )
    process.wait()


def android_launch_args(adb, config, backend=None):
    # adb joins argv into a remote shell command, so JSON needs shell quoting.
    extras = ["--es", "backend", backend] if backend else []
    return [
        *adb,
        "shell",
        "am",
        "start",
        "-W",
        "--activity-clear-task",
        "-n",
        app_package(config) + "/.MainActivity",
        "--es",
        "benchmark",
        shlex.quote(config),
        *extras,
    ]


def android_log_file(package):
    """The log the app tees its output to; see recordBenchmarkOutput."""
    return f"/sdcard/Android/data/{package}/files/benchmark.log"


def android_read(adb, path):
    """[path]'s bytes, or nothing while the app has not written the file yet."""
    result = subprocess.run(
        [*adb, "exec-out", "cat", path], check=False, capture_output=True
    )
    return result.stdout if result.returncode == 0 else b""


def android_capture(adb, config, output, log_file, backend=None):
    """Run once, reading the app's own log file instead of the lossy logcat stream."""
    package = app_package(config)
    call(*adb, "shell", "am", "force-stop", package)
    call(*adb, "shell", "rm", "-f", log_file)
    # Bound logcat to this launch; Android can reuse the PID of an earlier process.
    since = call(*adb, "shell", "date", "+%s.%N")
    logger = None
    try:
        call(*android_launch_args(adb, config, backend))
        pid = call(*adb, "shell", "pidof", package)
        with (output / "logcat.log").open("w") as log:
            logger = subprocess.Popen(
                [*adb, "logcat", f"--pid={pid}", "-T", since, "-v", "brief"],
                stdout=log,
                stderr=log,
            )

            def poll():
                (output / "app.log").write_bytes(android_read(adb, log_file))

            wait_for(output / "app.log", poll=poll, crash_log=output / "logcat.log")
    finally:
        if logger:
            stop(logger)
        call(*adb, "shell", "am", "force-stop", package)
    (output / "app.log").write_bytes(android_read(adb, log_file))


def android(args, output):
    android_capture(
        args.adb,
        args.config,
        output,
        android_log_file(app_package(args.config)),
        getattr(args, "backend", None),
    )


def ios(args, output):
    with (output / "app.log").open("w") as log:
        app = subprocess.Popen(
            ios_launch_args(
                args.device, args.config, args.simulator, getattr(args, "backend", None)
            ),
            env=dict(os.environ, SIMCTL_CHILD_MAP_BENCHMARK=args.config),
            stdout=log,
            stderr=log,
        )
        try:
            wait_for(output / "app.log", app)
        finally:
            if args.simulator:
                subprocess.run(
                    [
                        "xcrun",
                        "simctl",
                        "terminate",
                        args.device,
                        app_package(args.config),
                    ],
                    capture_output=True,
                    check=False,
                )
            # devicectl --console forwards termination to the launched process.
            stop(app)


def desktop(args, output):
    executable = Path(args.app).resolve()
    with (output / "app.log").open("w") as log:
        app = subprocess.Popen(
            [str(executable), *backend_args(getattr(args, "backend", None))],
            env=dict(os.environ, MAP_BENCHMARK=args.config),
            stdout=log,
            stderr=log,
        )
        try:
            wait_for(output / "app.log")
        finally:
            stop_desktop(app)


class WebBundleHandler(http.server.SimpleHTTPRequestHandler):
    extensions_map: ClassVar[dict[str, str]] = {
        **http.server.SimpleHTTPRequestHandler.extensions_map,
        ".js": "text/javascript",
        ".mjs": "text/javascript",
        ".wasm": "application/wasm",
    }

    def log_message(self, format, *args):
        pass


def serve_web(directory, playwright, args, output):
    handler = functools.partial(WebBundleHandler, directory=str(directory))
    server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), handler)
    worker = threading.Thread(target=server.serve_forever, daemon=True)
    worker.start()
    try:
        subprocess.run(
            [
                "node",
                str(ROOT / "browser.cjs"),
                playwright,
                str(output),
                args.config,
                f"http://127.0.0.1:{server.server_port}/",
            ],
            check=True,
            timeout=150,
        )
    finally:
        server.shutdown()
        server.server_close()
        worker.join()


def web(args, output):
    call("mise", "run", "deps:chromium")
    playwright = str(
        Path(call("mise", "where", "npm:playwright")) / "node_modules/playwright"
    )
    app = Path(args.app or "demo-app/common/build/dist/js/productionExecutable")
    serve_web(app.resolve(), playwright, args, output)


def is_simulator(device):
    """Whether an iOS device identifier names a simulator rather than a physical iPhone."""
    devices = json.loads(call("xcrun", "simctl", "list", "devices", "--json"))[
        "devices"
    ]
    return device == "booted" or any(
        entry["udid"] == device for runtime in devices.values() for entry in runtime
    )


def android_compile_args(package):
    """Compile [package] ahead of time, so runs measure compiled code instead of JIT warm-up.

    An adb install leaves the app's code to the interpreter and JIT, which dominate a short run.
    """
    return ["shell", "cmd", "package", "compile", "-m", "speed", "-f", package]


def android_install(adb, apk, package):
    """Install [apk], replacing an app of the same name that is signed with another key."""
    result = subprocess.run(
        [*adb, "install", "-r", str(apk)], check=False, capture_output=True, text=True
    )
    if result.returncode:
        android_reinstall(adb, apk, package)


def android_reinstall(adb, apk, package):
    subprocess.run(
        [*adb, "uninstall", package], check=False, capture_output=True, text=True
    )
    call(*adb, "install", str(apk))


def android_compile(adb, apk, package):
    """Compile [package] ahead of time, so runs measure compiled code instead of JIT warm-up.

    An install leaves the app's code to the interpreter and JIT, which dominate a short run. Some
    devices refuse to compile a package that was updated in place, so install it cleanly once
    before giving up.
    """
    for attempt in range(1, 4):
        result = subprocess.run(
            [*adb, *android_compile_args(package)],
            check=False,
            capture_output=True,
            text=True,
        )
        if result.returncode == 0:
            return
        if attempt == 3:
            android_reinstall(adb, apk, package)
            call(*adb, *android_compile_args(package))
            return
        time.sleep(1)


def setup(platform, config, device=None, app=None, backend=None):
    """Install the app that runs [config] and return the launch context for [capture].

    [backend] pins the Compose app's render backend; the classic apps ignore it.
    """
    if platform == "desktop":
        app = app or desktop_launcher()
    context = {"device": device, "app": app, "backend": backend}
    if platform == "android":
        adb = [
            str(Path(call(".mise/bin/android-sdk-root")) / "platform-tools/adb"),
            "-s",
            device,
        ]
        package = app_package(config)
        apk = android_apk(config)
        android_install(adb, apk, package)
        android_compile(adb, apk, package)
        context["adb"] = adb
    elif platform == "ios":
        devices = json.loads(call("xcrun", "simctl", "list", "devices", "--json"))[
            "devices"
        ]
        simulator = device == "booted" or any(
            entry["udid"] == device for runtime in devices.values() for entry in runtime
        )
        app = app or ios_app(config, simulator)
        if simulator:
            call("xcrun", "simctl", "install", device, app)
        else:
            call(
                "xcrun",
                "devicectl",
                "device",
                "install",
                "app",
                "--device",
                device,
                app,
            )
        context["simulator"] = simulator
    return context


def capture(platform, context, config, output, repeat=1):
    """Run [config] [repeat] times into [output] and return the analyzed reports."""
    args = argparse.Namespace(config=config, **context)
    reports = []
    for index in range(repeat):
        directory = output if repeat == 1 else output / f"{index + 1:03d}"
        directory.mkdir(parents=True, exist_ok=True)
        {"android": android, "ios": ios, "desktop": desktop, "web": web}[platform](
            args, directory
        )
        reports.append(analyze(directory))
    return reports


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "platform", choices=("android", "ios", "desktop", "web", "analyze", "list")
    )
    parser.add_argument("--case", choices=sorted(CASES))
    parser.add_argument("--config", default="{}", help="JSON configuration overrides")
    parser.add_argument(
        "--implementation",
        choices=(
            "compose-imperative",
            "compose-declarative",
            "classic-android",
            "classic-ios",
        ),
    )
    parser.add_argument(
        "--device",
        help="Android serial, iOS simulator UDID, or physical iPhone identifier",
    )
    parser.add_argument(
        "--app",
        help="Desktop app executable (the Nucleus host's launcher by default), web "
        "distribution directory, or override iOS .app path",
    )
    parser.add_argument(
        "--backend",
        choices=BACKENDS,
        help="Render backend the Compose app starts with; defaults to the platform's",
    )
    parser.add_argument("--output", type=Path)
    parser.add_argument("--repeat", type=int, default=1)
    args = parser.parse_args()
    if args.platform == "list":
        print(json.dumps(CASES, indent=2))
        return
    if args.output is None:
        parser.error("--output is required")
    if args.platform == "analyze":
        print(json.dumps(analyze(args.output), indent=2))
        return
    if args.platform in ("android", "ios") and not args.device:
        parser.error("--device is required")
    if args.backend and args.platform == "web":
        parser.error("the browser renders with WebGL2 only")
    if args.repeat < 1:
        parser.error("--repeat must be positive")
    try:
        config = CASES.get(args.case, {}) | json.loads(args.config)
        if args.implementation:
            config["implementation"] = args.implementation
        config = canonical_config(config)
        validate_platform(args.platform, config)
    except (ValueError, TypeError) as error:
        parser.error(str(error))
    args.output.mkdir(parents=True, exist_ok=False)
    context = setup(args.platform, config, args.device, args.app, args.backend)
    for report in capture(args.platform, context, config, args.output, args.repeat):
        print(json.dumps(report, indent=2))


if __name__ == "__main__":
    main()
