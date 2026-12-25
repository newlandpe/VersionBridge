#!/usr/bin/env python3
"""Генерує src/main/resources/content/{items,entities}/<protocol>.txt.gz з pmmp/BedrockData.
    python3 tools/gen_content.py
"""
import gzip, io, json, pathlib, urllib.request

VERSIONS = {527: "1.19.0", 534: "1.19.10", 544: "1.19.20", 554: "1.19.30", 557: "1.19.40",
            560: "1.19.50", 567: "1.19.60", 575: "1.19.70", 582: "1.19.80", 589: "1.20.0",
            594: "1.20.10", 618: "1.20.30", 622: "1.20.40", 630: "1.20.50", 649: "1.20.60",
            662: "1.20.70", 671: "1.20.80"}
URL = "https://raw.githubusercontent.com/pmmp/BedrockData/bedrock-{}/{}"


def varint(f):
    result = shift = 0
    while True:
        b = f.read(1)[0]
        result |= (b & 0x7F) << shift
        if not b & 0x80:
            return result
        shift += 7


def signed(f):
    n = varint(f)
    return (n >> 1) ^ -(n & 1)


def text(f):
    return f.read(varint(f)).decode()


def payload(f, tag):
    if tag == 1:
        return f.read(1)[0]
    if tag == 3:
        return signed(f)
    if tag == 8:
        return text(f)
    if tag == 9:
        kind = f.read(1)[0]
        return [payload(f, kind) for _ in range(signed(f))]
    if tag == 10:
        out = {}
        while (child := f.read(1)[0]) != 0:
            name = text(f)
            out[name] = payload(f, child)
        return out
    raise ValueError(f"unexpected NBT tag {tag}")


def fetch(release, name):
    return urllib.request.urlopen(URL.format(release, name)).read()


def save(kind, protocol, names):
    out = pathlib.Path(__file__).parent.parent / "src/main/resources/content" / kind
    out.mkdir(parents=True, exist_ok=True)
    (out / f"{protocol}.txt.gz").write_bytes(gzip.compress("\n".join(sorted(names)).encode(), mtime=0))
    print(protocol, kind, len(names))


for protocol, release in VERSIONS.items():
    save("items", protocol, json.loads(fetch(release, "required_item_list.json")))
    f = io.BytesIO(fetch(release, "entity_identifiers.nbt"))
    tag = f.read(1)[0]
    text(f)
    save("entities", protocol, [e["id"] for e in payload(f, tag)["idlist"]])
