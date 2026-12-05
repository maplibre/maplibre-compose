"""Compare this repository's style API with the pinned style spec release.

Check layer types, source types, properties, transitions, and style-root
objects against the pinned MapLibre style specification.
"""

from __future__ import annotations

import argparse
import json
import pathlib
import re
import sys
import urllib.error
import urllib.request
from typing import Any, Literal

ROOT = pathlib.Path(__file__).resolve().parents[1]
SPEC_URL_TEMPLATE = (
    "https://raw.githubusercontent.com/maplibre/maplibre-style-spec/"
    "v{version}/src/reference/v8.json"
)
VERSIONS_TOML = pathlib.Path("gradle/libs.versions.toml")
MODULE = pathlib.Path("lib/maplibre-compose/src")

LAYER_TYPE = re.compile(r'\bLayer\([^)]*?\btype\s*=\s*(?:"([^"]+)"|([A-Z]\w*))')
STRING_CONSTANT = re.compile(r'\bconst val (\w+)\s*=\s*"([^"]+)"')
PROPERTY_WRITE = re.compile(r'\b(?P<kind>layout|paint|root)\(\s*"(?P<name>[^"]+)"')
TRANSITION_WRITE = re.compile(r'\bpaintTransition\(\s*"(?P<name>[^"]+)"')
TRANSITION_SUFFIX = "-transition"
SOURCE_TYPE_WRITE = re.compile(r'put\("type",\s*"([^"]+)"\)')
TOML_STRING = re.compile(r'^([A-Za-z0-9_-]+)\s*=\s*"([^"]+)"')
VERSION_STRING = re.compile(r"^(\d+)\.(\d+)(?:\.(\d+))?(?:[-+][0-9A-Za-z.-]+)?$")

Kind = Literal["layout", "paint", "root"]
PaintOrLayout = Literal["layout", "paint"]
PropKey = tuple[str, PaintOrLayout, str]
LayerWrites = tuple[list[tuple[Kind, str]], list[str]]

ROOT_KEYS = frozenset(
    {
        "id",
        "type",
        "metadata",
        "source",
        "source-layer",
        "minzoom",
        "maxzoom",
        "filter",
        "layout",
        "paint",
    }
)

# Spec paint/layout key this API satisfies by writing a different key.
ALIASES: dict[PropKey, PropKey] = {
    ("raster", "paint", "resampling"): ("raster", "paint", "raster-resampling"),
}

# Types this API exposes that the published spec does not list.
EXTRA_LAYER_TYPES = frozenset({"org.maplibre.location-puck"})
EXTRA_SOURCE_TYPES = frozenset({"custom-geometry"})

# Spec source types this API does not construct.
OMITTED_SOURCE_TYPES = frozenset({"video"})

# Style-root objects the imperative style API writes as typed Kotlin classes in
# `style/<Name>.kt`. `transition` is typed by `TransitionOptions` and audited by
# hand; `terrain` is not yet exposed.
ROOT_OBJECTS = ("light", "sky", "projection", "terrain")
OMITTED_ROOT_OBJECTS = frozenset({"terrain"})
STYLE_DIR = MODULE / "commonMain/kotlin/org/maplibre/compose/style"
ROOT_OBJECT_WRITE = re.compile(r'putExpression\(\s*"(?P<name>[^"]+)"')


class Version:
    """A dotted release number from the version catalog."""

    def __init__(self, major: int, minor: int, patch: int) -> None:
        self.major = major
        self.minor = minor
        self.patch = patch

    @classmethod
    def parse(cls, value: object) -> Version | None:
        """Parse a release. Issue URLs and other non-versions return None."""
        if not isinstance(value, str):
            return None
        match = VERSION_STRING.fullmatch(value)
        if match is None:
            return None
        return cls(int(match[1]), int(match[2]), int(match[3] or 0))

    def __le__(self, other: Version) -> bool:
        return (self.major, self.minor, self.patch) <= (
            other.major,
            other.minor,
            other.patch,
        )

    def __eq__(self, other: object) -> bool:
        if not isinstance(other, Version):
            return NotImplemented
        return (self.major, self.minor, self.patch) == (
            other.major,
            other.minor,
            other.patch,
        )

    def __str__(self) -> str:
        return f"{self.major}.{self.minor}.{self.patch}"


class Pins:
    """Engine and spec releases this repository ships."""

    def __init__(
        self,
        native_ffi: str | None = None,
        spec: Version | None = None,
    ) -> None:
        self.native_ffi = native_ffi
        self.spec = spec

    @classmethod
    def from_toml(cls, text: str) -> Pins:
        """Read the MapLibre pins from a `[versions]` catalog."""
        values = _toml_versions(text)
        spec = Version.parse(values.get("maplibre-styleSpec"))
        if spec is None:
            raise SystemExit(
                "error: gradle/libs.versions.toml has no maplibre-styleSpec version"
            )
        return cls(native_ffi=values.get("maplibre-nativeFfi"), spec=spec)


class SpecProperty:
    """One paint or layout property in the pinned style spec."""

    def __init__(
        self, layer: str, kind: PaintOrLayout, name: str, entry: dict[str, Any]
    ) -> None:
        self.layer = layer
        self.kind = kind
        self.name = name
        self.entry = entry

    @property
    def key(self) -> PropKey:
        return (self.layer, self.kind, self.name)


class KotlinApi:
    """Layer types and property writes collected from every Main source set."""

    def __init__(self) -> None:
        self.types: set[str] = set()
        self.writes: set[tuple[str, Kind, str]] = set()
        self.transitions: set[tuple[str, str]] = set()
        self.source_types: set[str] = set()

    def add_type(self, name: str) -> None:
        self.types.add(name)

    def add_write(self, layer: str, kind: Kind, name: str) -> None:
        self.writes.add((layer, kind, name))

    def add_transition(self, layer: str, name: str) -> None:
        self.transitions.add((layer, name))

    def kinds_written(self, layer: str, name: str) -> set[Kind]:
        return {
            kind
            for found_layer, kind, found_name in self.writes
            if found_layer == layer and found_name == name
        }


class Audit:
    """A catalog of notes, plus the subset that fail `--check`."""

    def __init__(self) -> None:
        self.lines: list[str] = []
        self.errors: list[str] = []

    def note(self, line: str) -> None:
        self.lines.append(line)

    def error(self, line: str) -> None:
        text = f"error: {line}"
        self.lines.append(text)
        self.errors.append(text)


def _toml_versions(text: str) -> dict[str, str]:
    values: dict[str, str] = {}
    in_versions = False
    for line in text.splitlines():
        stripped = line.strip()
        if stripped.startswith("["):
            in_versions = stripped == "[versions]"
            continue
        if not in_versions:
            continue
        match = TOML_STRING.match(stripped)
        if match:
            values[match[1]] = match[2]
    return values


def load_pins(root: pathlib.Path) -> Pins:
    """Pins from this repository's version catalog."""
    return Pins.from_toml((root / VERSIONS_TOML).read_text())


def load_spec(path: pathlib.Path | None, pins: Pins) -> tuple[dict[str, Any], str]:
    """Load v8.json from [path], or fetch the pinned spec release."""
    if path is not None:
        return json.loads(path.read_text()), str(path)
    url = SPEC_URL_TEMPLATE.format(version=pins.spec)
    request = urllib.request.Request(
        url, headers={"User-Agent": "maplibre-compose-style-spec-parity"}
    )
    try:
        with urllib.request.urlopen(request, timeout=30) as response:
            payload = response.read()
    except urllib.error.URLError as error:
        raise SystemExit(f"error: could not fetch {url}: {error}") from error
    return json.loads(payload), url


def spec_layer_types(spec: dict[str, Any]) -> dict[str, dict[str, Any]]:
    """Map each spec layer type to its type-level metadata."""
    return dict(spec["layer"]["type"]["values"])


def spec_properties(spec: dict[str, Any]) -> dict[PropKey, SpecProperty]:
    """Map (layer, kind, name) to each paint and layout property."""
    found: dict[PropKey, SpecProperty] = {}
    for layer_type in spec_layer_types(spec):
        for kind in ("layout", "paint"):
            table = spec.get(f"{kind}_{layer_type}") or {}
            for name, entry in table.items():
                if name in ROOT_KEYS or not isinstance(entry, dict):
                    continue
                prop = SpecProperty(layer_type, kind, name, entry)
                found[prop.key] = prop
    return found


def spec_sources(spec: dict[str, Any]) -> set[str]:
    """Style-spec source type names."""
    names: set[str] = set()
    for table in spec["source"]:
        if table.startswith("source_"):
            names.add(table.removeprefix("source_").replace("_", "-"))
    return names


def _kotlin_files(root: pathlib.Path, package: str) -> list[pathlib.Path]:
    """Main-source-set Kotlin files under a compose package."""
    found: list[pathlib.Path] = []
    base = root / MODULE
    if not base.is_dir():
        return found
    for source_set_dir in sorted(base.iterdir()):
        if not source_set_dir.name.endswith("Main"):
            continue
        package_dir = (
            source_set_dir / "kotlin" / "org" / "maplibre" / "compose" / package
        )
        if not package_dir.is_dir():
            continue
        for path in sorted(package_dir.rglob("*.kt")):
            if path.name.startswith("Unknown"):
                continue
            found.append(path)
    return found


def _writes_in(text: str) -> list[tuple[Kind, str]]:
    return [
        (match["kind"].lower(), match["name"])  # type: ignore[return-value]
        for match in PROPERTY_WRITE.finditer(text)
    ]


def _transitions_in(text: str) -> list[str]:
    return [match["name"] for match in TRANSITION_WRITE.finditer(text)]


def scan_layers(root: pathlib.Path) -> KotlinApi:
    """Collect layer types, property writes, and transition writes."""
    api = KotlinApi()
    shared: list[LayerWrites] = []
    typed: list[tuple[list[str], LayerWrites]] = []

    for path in _kotlin_files(root, "layers"):
        text = path.read_text()
        constants = dict(STRING_CONSTANT.findall(text))
        # A type is a string literal, or a string constant declared in the same file.
        types = [
            literal or constants[name] for literal, name in LAYER_TYPE.findall(text)
        ]
        writes = (_writes_in(text), _transitions_in(text))
        if types:
            typed.append((types, writes))
        else:
            shared.append(writes)

    for types, _ in typed:
        for layer_type in types:
            api.add_type(layer_type)

    def record(layer_type: str, writes: LayerWrites) -> None:
        properties, transitions = writes
        for kind, name in properties:
            api.add_write(layer_type, kind, name)
        for name in transitions:
            api.add_transition(layer_type, name)

    for writes in shared:
        for layer_type in api.types:
            record(layer_type, writes)

    for types, writes in typed:
        for layer_type in types:
            record(layer_type, writes)
    return api


def scan_sources(root: pathlib.Path) -> set[str]:
    """Source types this API constructs across Main source sets."""
    found: set[str] = set()
    for path in _kotlin_files(root, "sources"):
        text = path.read_text()
        found.update(SOURCE_TYPE_WRITE.findall(text))
    return found


def scan_root_objects(root: pathlib.Path) -> dict[str, set[str]]:
    """Map each style-root object to the spec property names its class writes."""
    found: dict[str, set[str]] = {}
    for name in ROOT_OBJECTS:
        path = root / STYLE_DIR / f"{name.capitalize()}.kt"
        if not path.is_file():
            continue
        found[name] = {
            match.group("name")
            for match in ROOT_OBJECT_WRITE.finditer(path.read_text())
        }
    return found


def _label(layer: str, kind: str, name: str) -> str:
    return f"{layer} {kind} {name}"


def _resolved_key(prop: SpecProperty) -> PropKey:
    return ALIASES.get(prop.key, prop.key)


def audit(
    spec: dict[str, Any],
    root: pathlib.Path = ROOT,
    pins: Pins | None = None,
) -> Audit:
    pins = pins or load_pins(root)
    report = Audit()
    types = spec_layer_types(spec)
    properties = spec_properties(spec)
    api = scan_layers(root)
    api.source_types = scan_sources(root)

    if pins.native_ffi:
        report.note(
            f"Pinned maplibre-native-ffi: {pins.native_ffi} "
            "(all platforms implement the whole pinned spec)"
        )

    _audit_layer_types(report, types, api)
    _audit_properties(report, properties, api)
    _audit_transitions(report, properties, api)
    _audit_sources(report, spec, api)
    _audit_root_objects(report, spec, scan_root_objects(root))
    return report


def _audit_layer_types(
    report: Audit,
    types: dict[str, dict[str, Any]],
    api: KotlinApi,
) -> None:
    report.note("Layer types")
    extra_layers = sorted(api.types - set(types) - EXTRA_LAYER_TYPES)
    known_extra = sorted(api.types & EXTRA_LAYER_TYPES)
    missing = sorted(set(types) - api.types)
    if known_extra:
        report.note("  extra (extension): " + ", ".join(known_extra))
    if extra_layers:
        report.error("unexpected extra layer types: " + ", ".join(extra_layers))
    if missing:
        report.error("missing layer types: " + ", ".join(missing))
    if not extra_layers and not missing:
        report.note("  spec types: all present")


def _audit_properties(
    report: Audit,
    properties: dict[PropKey, SpecProperty],
    api: KotlinApi,
) -> None:
    report.note("Layer properties")
    aliases: list[str] = []
    property_errors = 0

    for prop in sorted(properties.values(), key=lambda item: item.key):
        target = _resolved_key(prop)
        written = target in api.writes
        if prop.key != target and written:
            aliases.append(f"{prop.layer} {prop.name} -> {target[2]}")

        other_kinds = sorted(
            kind
            for kind in api.kinds_written(prop.layer, prop.name)
            if kind not in {target[1], "root"}
        )
        if other_kinds and not written:
            report.error(
                f"{_label(*prop.key)} written as {other_kinds[0]}, "
                f"spec says {prop.kind}"
            )
            property_errors += 1
            continue

        if not written:
            report.error(f"{_label(*prop.key)} missing")
            property_errors += 1

    extras = _extra_properties(properties, api)
    if extras:
        report.error("unexpected extra properties: " + ", ".join(extras))
        property_errors += 1
    for line in aliases:
        report.note(f"  alias: {line}")
    if property_errors == 0:
        report.note("  spec properties: complete")


def _audit_transitions(
    report: Audit,
    properties: dict[PropKey, SpecProperty],
    api: KotlinApi,
) -> None:
    report.note("Layer transitions")
    transition_errors = 0

    for prop in sorted(properties.values(), key=lambda item: item.key):
        if prop.kind != "paint" or not prop.entry.get("transition"):
            continue
        layer, _, name = _resolved_key(prop)
        if (layer, name) not in api.transitions:
            report.error(f"{layer} paint {name}{TRANSITION_SUFFIX} missing")
            transition_errors += 1

    extras = _extra_transitions(properties, api)
    if extras:
        report.error("unexpected extra transitions: " + ", ".join(extras))
        transition_errors += 1
    if transition_errors == 0:
        report.note("  spec transitions: complete")


def _extra_transitions(
    properties: dict[PropKey, SpecProperty], api: KotlinApi
) -> list[str]:
    spec_layers = {layer for layer, _, _ in properties}
    expected = {
        (resolved[0], resolved[2])
        for prop in properties.values()
        if prop.kind == "paint" and prop.entry.get("transition")
        for resolved in [_resolved_key(prop)]
    }
    extras: list[str] = []
    for layer, name in sorted(api.transitions):
        if layer not in spec_layers:
            continue
        if (layer, name) in expected:
            continue
        extras.append(f"{layer} paint {name}{TRANSITION_SUFFIX}")
    return extras


def _extra_properties(
    properties: dict[PropKey, SpecProperty], api: KotlinApi
) -> list[str]:
    spec_layers = {layer for layer, _, _ in properties}
    spec_keys = set(properties) | set(ALIASES.values())
    extras: list[str] = []
    for layer, kind, name in sorted(api.writes):
        if layer not in spec_layers:
            continue
        if (layer, kind, name) in spec_keys:
            continue
        if name in ROOT_KEYS or kind == "root":
            continue
        extras.append(_label(layer, kind, name))
    return extras


def _audit_root_objects(
    report: Audit,
    spec: dict[str, Any],
    written: dict[str, set[str]],
) -> None:
    report.note("Style-root objects")
    for name in ROOT_OBJECTS:
        table = spec.get(name)
        if not isinstance(table, dict):
            continue
        if name in OMITTED_ROOT_OBJECTS:
            report.note(f"  {name}: omitted")
            continue
        properties = {prop for prop, entry in table.items() if isinstance(entry, dict)}
        writes = written.get(name)
        if writes is None:
            report.error(f"{name}: no {name.capitalize()}.kt in {STYLE_DIR}")
            continue
        missing = sorted(properties - writes)
        extra = sorted(writes - properties)
        if missing:
            report.error(f"{name}: missing " + ", ".join(missing))
        if extra:
            report.error(f"{name}: unexpected extra " + ", ".join(extra))
        if not missing and not extra:
            report.note(f"  {name}: all present")


def _audit_sources(report: Audit, spec: dict[str, Any], api: KotlinApi) -> None:
    report.note("Source types")
    spec_source_types = spec_sources(spec)
    constructed = api.source_types
    extra_sources = sorted(constructed - spec_source_types - EXTRA_SOURCE_TYPES)
    missing_sources = sorted(spec_source_types - OMITTED_SOURCE_TYPES - constructed)
    known_extra = sorted(constructed & EXTRA_SOURCE_TYPES)
    omitted = sorted(spec_source_types & OMITTED_SOURCE_TYPES)
    if known_extra:
        report.note("  extra (extension): " + ", ".join(known_extra))
    if omitted:
        report.note("  omitted: " + ", ".join(omitted))
    if extra_sources:
        report.error("unexpected extra source types: " + ", ".join(extra_sources))
    if missing_sources:
        report.error("missing source types: " + ", ".join(missing_sources))
    if not extra_sources and not missing_sources:
        report.note("  spec types: all present")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--spec",
        type=pathlib.Path,
        help="Path to a v8.json. Fetches the pinned maplibre-styleSpec release "
        "when omitted.",
    )
    parser.add_argument(
        "--check",
        action="store_true",
        help="Exit 1 when an in-scope layer type, property, source type, or "
        "style-root property is out of date.",
    )
    args = parser.parse_args(argv)

    pins = load_pins(ROOT)
    spec, origin = load_spec(args.spec, pins)
    report = audit(spec, pins=pins)
    print(f"Style spec: {origin}")
    print()
    print("\n".join(report.lines))
    if args.check and report.errors:
        print(file=sys.stderr)
        print(
            "error: style API is behind the spec. See "
            ".agents/skills/style-spec-parity/SKILL.md.",
            file=sys.stderr,
        )
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
