#!/usr/bin/env python3
"""Generates src/main/resources/blocks/<protocol>.bin.gz: server state hash (1.26.70) -> client ID.

Джерела: axolotl-pm/BedrockData (теги bedrock-X.Y.Z) і BedrockBlockUpgradeSchema.
    python3 tools/gen_mappings.py <шлях до BedrockBlockUpgradeSchema> [шлях до canonical_block_states.nbt сервера]
"""
import gzip, io, json, pathlib, struct, sys, urllib.request

VERSIONS = {
    475: "1.18.0", 486: "1.18.10", 503: "1.18.30",
    527: "1.19.0", 534: "1.19.10", 544: "1.19.20", 554: "1.19.30", 557: "1.19.40",
    560: "1.19.50", 567: "1.19.60", 575: "1.19.70", 582: "1.19.80", 589: "1.20.0",
    594: "1.20.10", 618: "1.20.30", 622: "1.20.40", 630: "1.20.50", 649: "1.20.60",
    662: "1.20.70", 671: "1.20.80",
    685: "1.21.0", 712: "1.21.20", 729: "1.21.30", 748: "1.21.40", 766: "1.21.50",
    776: "1.21.60", 786: "1.21.70", 800: "1.21.80", 818: "1.21.90", 819: "1.21.93",
    844: "1.21.111", 859: "1.21.120", 898: "1.21.130",
    924: "1.26.0", 944: "1.26.10", 975: "1.26.20", 1001: "1.26.30",
    2168: "1.26.40", 2193: "1.26.50", 2225: "1.26.60",
}
FIRST_HASHED = 582
URL = "https://raw.githubusercontent.com/axolotl-pm/BedrockData/{}/canonical_block_states.nbt"


def varint(f):
    result = shift = 0
    while True:
        b = f.read(1)[0]
        result |= (b & 0x7F) << shift
        if not b & 0x80:
            return result
        shift += 7


def zigzag(n):
    return (n >> 1) ^ -(n & 1)


def text(f):
    return f.read(varint(f)).decode()


def payload(f, tag):
    if tag == 1:
        return ("byte", struct.unpack("b", f.read(1))[0])
    if tag == 3:
        return ("int", zigzag(varint(f)))
    if tag == 8:
        return ("string", text(f))
    if tag == 10:
        out = {}
        while (child := f.read(1)[0]) != 0:
            name = text(f)
            out[name] = payload(f, child)
        return out
    raise ValueError(f"unexpected NBT tag {tag}")


def read_palette(data):
    f = io.BytesIO(data)
    while f.tell() < len(data):
        tag = f.read(1)[0]
        text(f)
        root = payload(f, tag)
        yield root["name"][1], root["states"], root["version"][1]


def le_string(s):
    raw = s.encode()
    return struct.pack("<H", len(raw)) + raw


def block_hash(name, states):
    """FNV1a-32 of little-endian NBT, as used by blockNetworkIdsHashed."""
    out = b"\x0a" + le_string("") + b"\x08" + le_string("name") + le_string(name)
    out += b"\x0a" + le_string("states")
    for key in sorted(states):
        kind, value = states[key]
        if kind == "byte":
            out += b"\x01" + le_string(key) + struct.pack("b", value)
        elif kind == "int":
            out += b"\x03" + le_string(key) + struct.pack("<i", value)
        else:
            out += b"\x08" + le_string(key) + le_string(value)
    out += b"\x00\x00"
    h = 0x811C9DC5
    for byte in out:
        h = ((h ^ byte) * 0x01000193) & 0xFFFFFFFF
    return h


def value(tagged):
    (kind, v), = tagged.items()
    return (kind, v)


def values(mapping):
    return {k: value(v) for k, v in (mapping or {}).items()}


def flattened(rule, states):
    key = rule["flattenedProperty"]
    if key not in states:
        return None
    raw = str(states.pop(key)[1])
    raw = (rule.get("flattenedValueRemaps") or {}).get(raw, raw)
    return rule["prefix"] + raw + rule["suffix"]


def apply(schema, name, states):
    for rule in (schema.get("remappedStates") or {}).get(name, []):
        old = values(rule.get("oldState"))
        if all(states.get(k) == v for k, v in old.items()):
            new = values(rule.get("newState"))
            for key in rule.get("copiedState") or []:
                if key in states:
                    new[key] = states[key]
            if "newName" in rule:
                return rule["newName"], new
            rest = dict(states)
            return flattened(rule["newFlattenedName"], rest) or name, new

    states = dict(states)
    for key, v in (schema.get("addedProperties") or {}).get(name, {}).items():
        states.setdefault(key, value(v))
    for key in (schema.get("removedProperties") or {}).get(name, []):
        states.pop(key, None)

    remaps = (schema.get("remappedPropertyValues") or {}).get(name, {})
    index = schema.get("remappedPropertyValuesIndex") or {}

    def remap(prop, v):
        for pair in index.get(remaps.get(prop), []):
            if value(pair["old"]) == v:
                return value(pair["new"])
        return v

    renames = (schema.get("renamedProperties") or {}).get(name, {})
    moved = {new: remap(old, states.pop(old)) for old, new in renames.items() if old in states}
    for prop in remaps:
        if prop in states and prop not in renames:
            states[prop] = remap(prop, states[prop])
    states.update(moved)

    if name in (schema.get("renamedIds") or {}):
        return schema["renamedIds"][name], states
    rule = (schema.get("flattenedProperties") or {}).get(name)
    if rule:
        return flattened(rule, states) or name, states
    return name, states


def load_schemas(root):
    schemas = []
    for path in sorted(pathlib.Path(root, "nbt_upgrade_schema").glob("*.json")):
        s = json.loads(path.read_text())
        version = (s["maxVersionMajor"] << 24 | s["maxVersionMinor"] << 16
                   | s["maxVersionPatch"] << 8 | s["maxVersionRevision"])
        schemas.append((version, s))
    return schemas


def upgrade(schemas, counts, name, states, version):
    for schema_version, schema in schemas:
        if version > schema_version or (version == schema_version and counts[schema_version] == 1):
            continue
        name, states = apply(schema, name, states)
    return name, states


def main():
    schemas = load_schemas(sys.argv[1])
    counts = {}
    for version, _ in schemas:
        counts[version] = counts.get(version, 0) + 1
    if len(sys.argv) >= 3:
        latest_bytes = pathlib.Path(sys.argv[2]).read_bytes()
    else:
        latest_bytes = urllib.request.urlopen(URL.format("master")).read()
    server_palette = [(n, s, block_hash(n, s)) for n, s, _ in read_palette(latest_bytes)]
    latest = {h for _, _, h in server_palette}
    print("air", block_hash("minecraft:air", {}), "latest states", len(latest))

    out_dir = pathlib.Path(__file__).parent.parent / "src/main/resources/blocks"
    out_dir.mkdir(parents=True, exist_ok=True)
    for protocol, release in VERSIONS.items():
        exact_pairs = {}
        by_name = {}
        total, matched = 0, 0
        fallback = None
        data = urllib.request.urlopen(URL.format("bedrock-" + release)).read()
        # Several client states can upgrade to one server state (facing_direction 0, 1 and 2 all become
        # "north"). The first one wins, so vertical values, meaningless for these blocks, go last.
        entries = sorted(enumerate(read_palette(data)),
                         key=lambda e: e[1][0].endswith(("chest", "furnace", "smoker", "stonecutter_block"))
                         and e[1][1].get("facing_direction", ("int", 2))[1] < 2)
        for index, (name, states, version) in entries:
            client_id = block_hash(name, states) if protocol >= FIRST_HASHED else index
            if name == "minecraft:info_update" and fallback is None:
                fallback = client_id
            up_name, up_states = upgrade(schemas, counts, name, states, version)
            server = block_hash(up_name, up_states)
            exact_pairs.setdefault(server, client_id)
            by_name.setdefault(up_name, []).append((up_states, client_id))
            total += 1
            matched += server in latest

        # Second pass: for new server states (addedProperties in 1.26.50–1.26.70),
        # whose block name exists on the client, find the closest state by matching properties.
        # Write them AFTER exact pairs so BlockMapping.toServer() always returns the exact canonical state.
        fallback_pairs = {}
        server_covered = 0
        for s_name, s_states, s_hash in server_palette:
            if s_hash in exact_pairs:
                server_covered += 1
                continue
            candidates = by_name.get(s_name)
            if not candidates:
                continue
            best_score = -1
            best_client = None
            for c_up_states, c_id in candidates:
                score = sum(1 for k, v in c_up_states.items() if s_states.get(k) == v)
                if score > best_score:
                    best_score = score
                    best_client = c_id
            if best_client is not None:
                fallback_pairs[s_hash] = best_client
                server_covered += 1

        all_pairs = list(exact_pairs.items()) + list(fallback_pairs.items())
        blob = struct.pack(">II", fallback, len(all_pairs))
        blob += b"".join(struct.pack(">II", k, v) for k, v in all_pairs)
        (out_dir / f"{protocol}.bin.gz").write_bytes(gzip.compress(blob, mtime=0))
        print(f"{protocol} {release}: client={matched}/{total} exact, server={server_covered}/{len(server_palette)} (+{len(fallback_pairs)} fallback)")


if __name__ == "__main__":
    main()
