#!/usr/bin/env bash
# Usage: e2e/build_bot.sh GOPHERTUNNEL_TAG BEDROCK_PROTOCOL OUTPUT
set -euo pipefail
tag=$1
protocol=$2
mkdir -p "$(dirname "$3")"
out=$(realpath "$3")
here=$(cd "$(dirname "$0")" && pwd)
src=$(mktemp -d)
work=$(mktemp -d)

git clone -q --depth 1 --branch "$tag" https://github.com/Sandertv/gophertunnel "$src"
result=$(python3 "$here/patch_gophertunnel.py" "$src")
echo "$result"

cp "$here/bot/main.go" "$work/"
cd "$work"
go mod init e2ebot
go mod edit -require="github.com/sandertv/gophertunnel@$tag" -replace="github.com/sandertv/gophertunnel=$src"
if [[ $result == *"needs go-raknet"* ]]; then
  go mod edit -require=github.com/sandertv/go-raknet@v1.14.1
fi
if (( protocol < 554 )); then
  # Bedrock clients before 1.19.30 use RakNet 10 and send a compressed Login
  # batch immediately. go-raknet always advertises protocol 11, which makes
  # WaterdogPE wait for an uncompressed RequestNetworkSettings packet instead.
  raknet_version=$(go list -m -f '{{.Version}}' github.com/sandertv/go-raknet)
  raknet_module=$(go mod download -json "github.com/sandertv/go-raknet@$raknet_version" | python3 -c 'import json,sys; print(json.load(sys.stdin)["Dir"])')
  raknet_src="$work/go-raknet"
  mkdir -p "$raknet_src"
  cp -a "$raknet_module/." "$raknet_src/"
  chmod -R u+w "$raknet_src"
  python3 - "$raknet_src/conn.go" <<'PY'
import pathlib
import sys

path = pathlib.Path(sys.argv[1])
source = path.read_text()
count = source.count("protocolVersion byte = 11")
if count != 1:
    raise SystemExit("could not set legacy RakNet protocol version")
source = source.replace("protocolVersion byte = 11", "protocolVersion byte = 10", 1)
path.write_text(source)
PY
  go mod edit -replace="github.com/sandertv/go-raknet=$raknet_src"
fi
go mod tidy
go build -o "$out" .
