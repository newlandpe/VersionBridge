#!/usr/bin/env python3
"""Print the CI matrix. Tags were read from CurrentProtocol in each gophertunnel tag (2026-12-26).

Protocol 843 has no gophertunnel release, so it has no bot.
"""
import json
import os
import sys

TAGS = {
    475: "v1.18.2",
    486: "v1.19.6",
    503: "v1.19.13",
    527: "v1.21.2",
    534: "v1.23.0",
    544: "v1.24.4",
    545: "v1.24.6",
    554: "v1.24.13",
    557: "v1.25.2",
    560: "v1.26.1",
    567: "v1.27.3",
    568: "v1.27.4",
    575: "v1.28.2",
    582: "v1.29.0",
    589: "v1.30.0",
    594: "v1.31.1",
    618: "v1.32.2",
    622: "v1.33.0",
    630: "v1.34.1",
    649: "v1.35.0",
    662: "v1.36.1",
    671: "v1.37.0",
    685: "v1.38.0",
    686: "v1.39.3",
    712: "v1.40.1",
    729: "v1.41.1",
    748: "v1.42.2",
    766: "v1.43.1",
    776: "v1.44.0",
    786: "v1.45.1",
    800: "v1.46.0",
    818: "v1.47.6",
    819: "v1.48.1",
    827: "v1.49.1",
    844: "v1.50.1",
    859: "v1.51.0",
    860: "v1.51.1",
    898: "v1.53.0",
    924: "v1.54.0",
    944: "v1.55.2",
    975: "v1.56.2",
    1001: "v1.57.1",
    2168: "v1.59.0",
    2169: "v1.61.0",
    2193: "v1.62.0",
    2225: "v1.63.0",
    2259: "v1.64.1",
}

requested = os.environ.get("E2E_PROTOCOLS", "all").strip().lower()
if requested == "all" or not requested:
    protocols = sorted(TAGS)
else:
    try:
        protocols = [int(value.strip()) for value in requested.split(",")]
    except ValueError:
        raise SystemExit(f"invalid E2E_PROTOCOLS value: {requested}")
    unknown = [protocol for protocol in protocols if protocol not in TAGS]
    if unknown:
        raise SystemExit(f"unsupported E2E protocol(s): {unknown}")

include = [{"protocol": p, "gophertunnel": TAGS[p]} for p in protocols]
line = f"matrix={json.dumps({'include': include})}"
with open(os.environ.get("GITHUB_OUTPUT", "/dev/stdout"), "a") as f:
    f.write(line + "\n")
