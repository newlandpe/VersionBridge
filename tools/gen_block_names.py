#!/usr/bin/env python3
"""Generate vanilla block identifier tables used to filter StartGame block properties."""
import gzip
import pathlib
import urllib.request

from gen_mappings import URL, VERSIONS, read_palette

ROOT = pathlib.Path(__file__).parent.parent / "src/main/resources/content/blocks"

for protocol, release in VERSIONS.items():
    data = urllib.request.urlopen(URL.format("bedrock-" + release)).read()
    names = sorted({name for name, _, _ in read_palette(data)})
    ROOT.mkdir(parents=True, exist_ok=True)
    (ROOT / f"{protocol}.txt.gz").write_bytes(
        gzip.compress(("\n".join(names) + "\n").encode(), mtime=0))
    print(protocol, "block names", len(names))
