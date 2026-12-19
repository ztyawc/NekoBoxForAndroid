#!/usr/bin/env bash
# Preserve the patched native sources and resolved modules used in this run.
set -euo pipefail
: "${RUNNER_TEMP:?}" "${VERSION:?}"
root="NekoBox-$VERSION-source"
tmp=$(mktemp -d "$RUNNER_TEMP/sources.XXXXXXXX")
mkdir -p "$tmp/$root" dist
for checkout in android sing-box libneko gomobile; do
  git -C "../$checkout" archive --format=tar --prefix="$checkout/" HEAD |
    tar -xf - -C "$tmp/$root"
  printf '%s  %s\n' "$(git -C "../$checkout" rev-parse HEAD)" "$checkout" >> "$tmp/$root/COMMITS"
done
cp libcore/go.mod libcore/go.sum "$tmp/$root/android/libcore/"
git -C ../sing-box diff --binary HEAD | git -C "$tmp/$root/sing-box" apply --whitespace=nowarn -
cp app/src/main/assets/COPYING "$tmp/$root/COPYING"
cp docs/release.zh-CN.md "$tmp/$root/README.md"
tar -C "$tmp" -czf "dist/$root.tar.gz" "$root"
tar -tzf "dist/$root.tar.gz" > "$RUNNER_TEMP/source-files"
for file in android/libcore/internal/custom/outbound.go android/app/build.gradle.kts \
  android/.github/workflows/release.yml sing-box/go.mod gomobile/go.mod libneko/go.mod; do
  grep -Fx "$root/$file" "$RUNNER_TEMP/source-files"
done
