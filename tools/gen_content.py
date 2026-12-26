#!/usr/bin/env python3
"""Generate exact item and entity palettes for every supported Bedrock protocol."""
import gzip
import json
import pathlib
import urllib.request

PALETTE_BUILDS = {
    475: "1.18.0.02", 486: "1.18.11.01", 503: "1.18.30.04",
    527: "1.19.1.01", 534: "1.19.10.03", 544: "1.19.20.02", 545: "1.19.21.01",
    554: "1.19.30.04", 557: "1.19.40.02", 560: "1.19.50.02", 567: "1.19.62.01",
    568: "1.19.63.01", 575: "1.19.70.02", 582: "1.19.80.02", 589: "1.20.0.01",
    594: "1.20.11.01", 618: "1.20.30.02",
    622: "1.20.40.01", 630: "1.20.50.03", 649: "1.20.61.01", 662: "1.20.71.01",
    671: "1.20.80.05", 685: "1.21.0.03", 686: "1.21.2.02", 712: "1.21.20.03",
    729: "1.21.30.03",
    748: "1.21.42.01", 766: "1.21.50.10", 776: "1.21.60.10", 786: "1.21.70.04",
    800: "1.21.80.3", 818: "1.21.90.3", 819: "1.21.93.1", 827: "1.21.100.6",
    843: "1.21.111.1", 844: "1.21.111.1", 859: "1.21.120.4", 860: "1.21.124.2",
    898: "1.21.130.3", 924: "1.26.0.2", 944: "1.26.10.4",
    975: "1.26.20.5", 1001: "1.26.30.5", 2168: "1.26.40.8", 2169: "1.26.45.1",
    2193: "1.26.51.1", 2225: "1.26.60.6", 2259: "1.26.70.3",
}
BASE_URL = "https://raw.githubusercontent.com/mc-zuri/bedrock-data/main/release/{}/{}.json.gz"
VERSIONS_URL = "https://raw.githubusercontent.com/mc-zuri/bedrock-data/main/versions.json"
ROOT = pathlib.Path(__file__).parent.parent / "src/main/resources/content"


def fetch_json(build, name):
    url = BASE_URL.format(build, name)
    with urllib.request.urlopen(url) as response:
        return json.loads(gzip.decompress(response.read()))


def save_names(kind, protocol, names):
    directory = ROOT / kind
    directory.mkdir(parents=True, exist_ok=True)
    names = list(names)
    payload = "\n".join(sorted(names)).encode()
    (directory / f"{protocol}.txt.gz").write_bytes(gzip.compress(payload, mtime=0))
    print(protocol, kind, len(names))


def save_item_ids(protocol, items):
    directory = ROOT / "item-runtime-ids"
    directory.mkdir(parents=True, exist_ok=True)
    payload = "".join(f"{item['name']}\t{item['id']}\n" for item in sorted(items, key=lambda item: item["name"]))
    (directory / f"{protocol}.txt.gz").write_bytes(gzip.compress(payload.encode(), mtime=0))
    print(protocol, "item runtime IDs", len(items))


def save_entity_ids(protocol, entities):
    directory = ROOT / "entity-runtime-ids"
    directory.mkdir(parents=True, exist_ok=True)
    payload = "".join(f"{entity['name']}\t{entity['id']}\n"
                      for entity in sorted(entities, key=lambda entity: entity["name"]))
    (directory / f"{protocol}.txt.gz").write_bytes(gzip.compress(payload.encode(), mtime=0))
    print(protocol, "entity runtime IDs", len(entities))


def save_biome_ids(protocol, biomes):
    directory = ROOT / "biome-ids"
    directory.mkdir(parents=True, exist_ok=True)
    ids = sorted({int(biome["id"]) for biome in biomes})
    payload = "\n".join(str(biome_id) for biome_id in ids) + "\n"
    (directory / f"{protocol}.txt.gz").write_bytes(gzip.compress(payload.encode(), mtime=0))
    print(protocol, "biome IDs", len(ids))


releases = set(json.loads(urllib.request.urlopen(VERSIONS_URL).read())["release"]["builds"])
missing = set(PALETTE_BUILDS.values()) - releases
if missing:
    raise RuntimeError(f"BDS palette builds missing from source: {sorted(missing)}")

for protocol, build in PALETTE_BUILDS.items():
    items = fetch_json(build, "items")["items"]
    entities = fetch_json(build, "entities")["entities"]
    biomes = fetch_json(build, "biomes")["biomes"]
    save_names("items", protocol, (item["name"] for item in items))
    save_names("entities", protocol, (entity["name"] for entity in entities))
    save_names("biomes", protocol, (biome["name"] for biome in biomes))
    save_item_ids(protocol, items)
    save_entity_ids(protocol, entities)
    save_biome_ids(protocol, biomes)
