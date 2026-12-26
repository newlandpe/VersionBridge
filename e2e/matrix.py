#!/usr/bin/env python3
"""Build the CI matrix: for every protocol, the newest gophertunnel tag that speaks it."""
import json
import os
import pathlib
import re
import subprocess

MODULE = "github.com/sandertv/gophertunnel"
LOW, NATIVE = 475, 2259


def go(*args):
    return subprocess.check_output(["go", *args], text=True)


def version_key(tag):
    return [int(n) for n in re.findall(r"\d+", tag)]


def supported():
    """Protocols listed in the plugin's ProtocolVersion source file."""
    found = set()
    for path in pathlib.Path("src").rglob("ProtocolVersion.java"):
        for n in re.findall(r"\b\d{3,4}\b", path.read_text()):
            if LOW <= int(n) <= NATIVE:
                found.add(int(n))
    return found


def main():
    tags = json.loads(go("list", "-m", "-versions", "-json", MODULE))["Versions"]
    by_protocol = {}
    for tag in sorted(tags, key=version_key, reverse=True):
        info = json.loads(go("mod", "download", "-json", f"{MODULE}@{tag}"))
        source = pathlib.Path(info["Dir"], "minecraft/protocol/info.go")
        match = source.exists() and re.search(r"CurrentProtocol\s*=\s*(\d+)", source.read_text())
        if not match:
            continue
        protocol = int(match[1])
        if protocol < LOW:
            break
        if protocol <= NATIVE:
            by_protocol.setdefault(protocol, tag)

    wanted = supported()
    if wanted:
        wanted.add(NATIVE)
        missing = sorted(wanted - by_protocol.keys())
        by_protocol = {p: t for p, t in by_protocol.items() if p in wanted}
    else:
        missing = []
        print("::warning::ProtocolVersion.java not found or has no numbers; using all releases")

    if not by_protocol:
        raise SystemExit("no protocols found")

    include = [{"protocol": p, "gophertunnel": t} for p, t in sorted(by_protocol.items())]
    summary = f"Bot coverage: {len(include)} protocols\n\nNo gophertunnel release for: {missing or 'none'}\n"
    print(summary)
    if missing:
        print(f"::warning::Protocols without a bot: {missing}")
    with open(os.environ["GITHUB_OUTPUT"], "a") as f:
        f.write(f"matrix={json.dumps({'include': include})}\n")
    with open(os.environ["GITHUB_STEP_SUMMARY"], "a") as f:
        f.write(summary)


if __name__ == "__main__":
    main()
