#!/usr/bin/env python3
"""Generate server-to-client item aliases from BedrockItemUpgradeSchema.

Output lines: server name, client name, meta (-1 means a plain rename: any meta).
Run after gen_content.py, which provides the item palettes.
"""
import gzip
import io
import json
import pathlib
import tarfile
import urllib.request

COMMIT = "51bb806a0feb0eae2b52a49d116b4719e19632db"
URL = f"https://codeload.github.com/axolotl-pm/BedrockItemUpgradeSchema/tar.gz/{COMMIT}"
ROOT = pathlib.Path(__file__).parent.parent / "src/main/resources/content"
SERVER_PROTOCOL = 2259


def load_schemas():
    with urllib.request.urlopen(URL) as response:
        archive = tarfile.open(fileobj=io.BytesIO(response.read()), mode="r:gz")
    files = sorted((m for m in archive.getmembers()
                    if "/id_meta_upgrade_schema/" in m.name and m.name.endswith(".json")),
                   key=lambda m: m.name)
    return [json.load(archive.extractfile(m)) for m in files]


def upgrade(schemas, name, meta):
    split = False
    for schema in schemas:
        metas = schema.get("remappedMetas", {}).get(name, {})
        if str(meta) in metas:
            name, meta, split = metas[str(meta)], 0, True
        else:
            name = schema.get("renamedIds", {}).get(name, name)
    return name, split


def palette(protocol, kind="items"):
    return set(gzip.decompress((ROOT / kind / f"{protocol}.txt.gz").read_bytes()).decode().split())


def main():
    schemas = load_schemas()
    metas = {}
    for schema in schemas:
        for name, values in schema.get("remappedMetas", {}).items():
            metas.setdefault(name, {0}).update(int(value) for value in values)

    server = palette(SERVER_PROTOCOL)
    server_entities = palette(SERVER_PROTOCOL, "entities")
    output = ROOT / "item-renames"
    output.mkdir(parents=True, exist_ok=True)
    for path in sorted((ROOT / "items").glob("*.txt.gz"), key=lambda p: int(p.name.split(".")[0])):
        protocol = int(path.name.split(".")[0])
        client = palette(protocol)
        # Spawn eggs of mobs this client does not have must stay unknown.
        missing_eggs = {f"{entity}_spawn_egg" for entity in server_entities - palette(protocol, "entities")}
        aliases = {}
        conflicts = 0
        for old in sorted(client):
            for meta in sorted(metas.get(old, {0})):
                new, split = upgrade(schemas, old, meta)
                if new == old or new not in server or new in client or new in missing_eggs:
                    continue
                if new in aliases:
                    conflicts += 1
                # The first one is shown to the client; all of them map back to the server name.
                aliases.setdefault(new, []).append((old, meta if split else -1))
        payload = "".join(f"{new}\t{old}\t{meta}\n"
                          for new, olds in sorted(aliases.items()) for old, meta in olds)
        (output / f"{protocol}.txt.gz").write_bytes(gzip.compress(payload.encode(), mtime=0))
        print(protocol, "item renames", len(aliases), "ambiguous", conflicts)


if __name__ == "__main__":
    main()
