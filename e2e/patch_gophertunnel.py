#!/usr/bin/env python3
"""Teach an old gophertunnel release the built-in packs that newer releases know.

Without this the old bot aborts with "texture pack ... not downloaded" when the
server lists a built-in pack in ResourcePackStack.
"""
import pathlib
import re
import sys

PACKS = [
    ("d34cfa4b-2ad1-453d-a0db-668b429a3ea0", "1.26.40"),
    ("b41c2785-c512-4a49-af56-3a87afd47c57", "1.21.30"),
    ("a4df0cb3-17be-4163-88d7-fcf7002b935d", "1.21.20"),
    ("d19adffe-a2e1-4b02-8436-ca4583368c89", "1.21.10"),
    ("85d5603d-2824-4b21-8044-34f441f4fce1", "1.21.0"),
    ("e977cd13-0a11-4618-96fb-03dfe9c43608", "1.20.60"),
    ("0674721c-a0aa-41a1-9ba8-1ed33ea3e7ed", "1.20.50"),
    ("0fba4063-dba1-4281-9b89-ff9390653530", "1.0.0"),
    ("44244b83-63dd-44f1-8371-f3afdec4807f", "0.0.1"),
]

path = pathlib.Path(sys.argv[1], "minecraft/conn.go")
source = path.read_text()
entries = "".join(f'\t{{uuid: "{u}", version: "{v}"}},\n' for u, v in PACKS)
source, count = re.subn(
    r"var exemptedPacks = \[\]exemptedResourcePack\{\n.*?\n\}\n",
    lambda _: "var exemptedPacks = []exemptedResourcePack{\n" + entries + "}\n",
    source,
    flags=re.S,
)
if count:
    path.write_text(source)
    print("patched built-in resource pack exemptions")
else:
    source = path.read_text()
    entries = "".join(f'\t"{u}_{v}": {{}},\n' for u, v in PACKS)
    declaration = "var e2eExemptedPacks = map[string]struct{}{\n" + entries + "}\n\n"
    source, inserted = re.subn(
        r"(func \(conn \*Conn\) hasPack\(uuid string, version string, hasBehaviours bool\) bool \{\n)",
        lambda match: declaration + match.group(1) +
        '\tif !hasBehaviours {\n\t\tif _, ok := e2eExemptedPacks[uuid+"_"+version]; ok {\n\t\t\treturn true\n\t\t}\n\t}\n',
        source,
        count=1,
    )
    if inserted:
        path.write_text(source)
    print("patched built-in resource pack exemptions" if inserted else "no resource pack exemption hook in this release")

# go-raknet below 1.14 cannot answer RakNet cookies, which WaterdogPE requires.
# Port the release to 1.14.1; the caller must then require that version.
mod = pathlib.Path(sys.argv[1], "go.mod").read_text()
minor = re.search(r"go-raknet v1\.(\d+)", mod)
if minor and int(minor[1]) < 14:
    for file in pathlib.Path(sys.argv[1], "minecraft").glob("*.go"):
        text = file.read_text()
        new = text.replace("raknet.ErrConnectionClosed", "net.ErrClosed")
        # go-raknet exposed ErrConnectionClosed as a function while net.ErrClosed
        # is an error value. Keep the same semantics with errors.Is.
        new, err_closed_calls = re.subn(r"net\.ErrClosed\((\w+)\)", r"errors.Is(\1, net.ErrClosed)", new)
        new = re.sub(r'(raknet\.\w+\{[^{}\n]*?)ErrorLog: log\.New\([^()\n]*, "", 0\),? ?', r"\1", new)
        if err_closed_calls and '"errors"' not in new:
            new = new.replace("import (\n", 'import (\n\t"errors"\n', 1)
        if "raknet." not in new:
            new = re.sub(r'^\s*"github\.com/sandertv/go-raknet"\n', "", new, flags=re.M)
        if "io." not in new:
            new = re.sub(r'^\s*"io"\n', "", new, flags=re.M)
        if "ioutil." not in new:
            new = re.sub(r'^\s*"io/ioutil"\n', "", new, flags=re.M)
        if new != text:
            if "net.ErrClosed" in new and '"net"' not in new:
                new = new.replace("import (\n", 'import (\n\t"net"\n', 1)
            file.write_text(new)
    print("needs go-raknet v1.14.1")
