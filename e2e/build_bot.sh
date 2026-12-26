#!/usr/bin/env bash
# Usage: e2e/build_bot.sh GOPHERTUNNEL_TAG OUTPUT
set -euo pipefail
tag=$1
mkdir -p "$(dirname "$2")"
out=$(realpath "$2")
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
go mod tidy
go build -o "$out" .
