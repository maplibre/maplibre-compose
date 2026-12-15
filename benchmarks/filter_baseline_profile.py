"""Merge and filter Human-Readable ART baseline profiles for :lib:maplibre-compose."""

from __future__ import annotations

import argparse
import re
import sys
from pathlib import Path

INCLUDED_PREFIXES = (
    "Lorg/maplibre/compose/",
    "Lorg/maplibre/nativeffi/",
)

EXCLUDED_PREFIXES = (
    "Lorg/maplibre/compose/demoapp/",
    "Lorg/maplibre/compose/benchmark/",
    "Lorg/maplibre/compose/material3/",
    "Lorg/maplibre/compose/location/",
)

# Canonical ART flag order in HRF baseline profiles: H (hot), S (startup), P (post-startup).
FLAG_ORDER = ("H", "S", "P")
RULE_RE = re.compile(r"^([HSP]*)(L[^;]+;(?:->.*)?)$")


def is_included_descriptor(descriptor: str) -> bool:
    """Return True when [descriptor] belongs to maplibre-compose or maplibre-native-ffi."""
    return descriptor.startswith(INCLUDED_PREFIXES) and not descriptor.startswith(
        EXCLUDED_PREFIXES
    )


def merge_profiles(inputs: list[str]) -> list[str]:
    """Merge HRF baseline profile lines, uniting flags on duplicate method entries."""
    merged: dict[str, set[str]] = {}
    for text in inputs:
        for raw_line in text.splitlines():
            line = raw_line.strip()
            if not line or line.startswith("#"):
                continue
            match = RULE_RE.match(line)
            if not match:
                continue
            flags, descriptor = match.groups()
            if not is_included_descriptor(descriptor):
                continue
            entry = merged.setdefault(descriptor, set())
            entry.update(flags)

    result: list[str] = []
    for descriptor in sorted(merged):
        flags = set(merged[descriptor])
        # Mark every captured method hot (H) as well as its observed phase flags:
        # short profile-capture runs execute methods without hitting ART's JIT hotness
        # threshold, and dex2oat on Android 12 and earlier only AOT-compiles H methods.
        if "->" in descriptor:
            flags.add("H")
        flag_str = "".join(flag for flag in FLAG_ORDER if flag in flags)
        result.append(f"{flag_str}{descriptor}")
    return result


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--output",
        type=Path,
        required=True,
        help="Destination path for the filtered baseline-prof.txt.",
    )
    parser.add_argument(
        "inputs",
        type=Path,
        nargs="+",
        help="Input HRF baseline-prof.txt files to merge and filter.",
    )
    args = parser.parse_args(argv)

    texts = [path.read_text(encoding="utf-8") for path in args.inputs]
    rules = merge_profiles(texts)
    if not rules:
        print("Error: filtered baseline profile is empty.", file=sys.stderr)
        return 1

    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text("\n".join(rules) + "\n", encoding="utf-8")
    print(f"Wrote {len(rules)} baseline profile rules to {args.output}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
