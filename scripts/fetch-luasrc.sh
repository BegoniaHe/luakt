#!/usr/bin/env bash
# Clones or updates luasrc/dreamlua to the newest master of the Lua fork.
#
# dreamlua publishes no releases, so there is no version to pin: every run
# fetches the current master branch.
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
LUASRC_DIR="$REPO_ROOT/luasrc/dreamlua"
DREAMLUA_URL="${DREAMLUA_URL:-https://www.gitlink.org.cn/Begonia/dreamlua}"

if [[ -d "$LUASRC_DIR/.git" ]]; then
    git -C "$LUASRC_DIR" fetch --depth 1 origin master
    git -C "$LUASRC_DIR" reset --hard FETCH_HEAD
else
    mkdir -p "$(dirname "$LUASRC_DIR")"
    git clone --depth 1 --branch master "$DREAMLUA_URL" "$LUASRC_DIR"
fi
