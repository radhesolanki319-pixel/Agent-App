#!/usr/bin/env bash
# customize-bootstrap.sh — build the com.termai bootstrap for Agent App.
#
# Takes the pinned official Termux bootstrap (aarch64), rewrites every
# compiled-in com.termux path to com.termai (same length, so the rewrite is
# binary-safe), verifies hard gates, bakes in the dpkg wrapper fix (upstream
# .deb payloads carry literal /data/data/com.termux paths that stock dpkg
# cannot extract inside this app's sandbox), and writes the result to
# app/src/main/jniLibs/arm64-v8a/libtermux-bootstrap.so, where it ships in
# the APK and Android extracts it to nativeLibraryDir at install time.
#
# Usage: scripts/customize-bootstrap.sh [path-to-official-bootstrap.zip]
# Without an argument the official zip is downloaded (hash-pinned).
set -eu

OLD_PKG='com.termux'
NEW_PKG='com.termai'
BOOTSTRAP_VERSION='2025.03.28-r1+apt-android-7'
BOOTSTRAP_URL="https://github.com/termux/termux-packages/releases/download/bootstrap-${BOOTSTRAP_VERSION}/bootstrap-aarch64.zip"
BOOTSTRAP_SHA256='c8d702b6f742935001c37cda81b8ac69504a95d5cf28f2899532dd8cd4b057eb'
EXPECTED_ENTRIES=3490
# Extras delta: +bin/dpkg, +share/agent-app/dpkg-wrapper.sh,
# +share/agent-app/restore-dpkg-wrapper.sh, +etc/profile.d/96-dpkg-hold.sh,
# +etc/profile.d/97-dpkg-wrapper-guard.sh, +etc/dpkg/dpkg.cfg (6 files)
# and +2 directory entries (share/agent-app, etc/dpkg).
EXPECTED_FINAL_ENTRIES=3498

REPO_ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="$REPO_ROOT/app/src/main/jniLibs/arm64-v8a/libtermux-bootstrap.so"
EXTRAS="$REPO_ROOT/ci/bootstrap-extras"

fail() { echo "GATE FAIL: $*" >&2; exit 1; }

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

# --- 1. Obtain the pristine bootstrap and verify its pinned hash ---------
if [ "${1:-}" != "" ]; then
    cp "$1" "$WORK/bootstrap.zip"
else
    curl -sL -o "$WORK/bootstrap.zip" "$BOOTSTRAP_URL"
fi
echo "$BOOTSTRAP_SHA256  $WORK/bootstrap.zip" | sha256sum -c - || fail "bootstrap sha256 mismatch"

# --- 2. Entry-count gate on the pristine zip ------------------------------
ENTRIES=$(python3 -c 'import zipfile,sys; print(len(zipfile.ZipFile(sys.argv[1]).namelist()))' "$WORK/bootstrap.zip")
[ "$ENTRIES" -eq "$EXPECTED_ENTRIES" ] || fail "pristine zip entries $ENTRIES != $EXPECTED_ENTRIES"
echo "Pristine bootstrap: $ENTRIES entries, sha256 OK"

# --- 3. Extract + same-length binary-safe rewrite -------------------------
mkdir "$WORK/x" && cd "$WORK/x"
unzip -q "$WORK/bootstrap.zip"
FILES_BEFORE=$(find . -type f | wc -l)
grep -rl 'com\.termux' . | while IFS= read -r f; do
    sed -i 's|com\.termux|com.termai|g' "$f"
done
LEFT=$(grep -rl 'com\.termux' . | wc -l)
[ "$LEFT" -eq 0 ] || fail "$LEFT files still contain com.termux after rewrite"
[ "$(find . -type f | wc -l)" -eq "$FILES_BEFORE" ] || fail "file count changed during rewrite"
[ -z "$(find . -name '*com.termux*' -print -quit)" ] || fail "a file/dir name still contains com.termux"
readelf -d bin/bash | grep -q '/data/data/com.termai/files/usr/lib' \
    || fail "bin/bash RUNPATH does not point at com.termai prefix"
echo "Rewrite verified: 0 files with old string, file count $FILES_BEFORE unchanged, bash RUNPATH OK"

# --- 4. Bake in the dpkg wrapper fix --------------------------------------
mv bin/dpkg bin/dpkg-real
cp "$EXTRAS/dpkg-wrapper.sh" bin/dpkg
chmod 755 bin/dpkg
mkdir -p share/agent-app etc/dpkg
cp "$EXTRAS/dpkg-wrapper.sh" share/agent-app/
cp "$EXTRAS/restore-dpkg-wrapper.sh" share/agent-app/
# restore-dpkg-wrapper.sh is executed directly by dpkg's post-invoke hook.
chmod 755 share/agent-app/dpkg-wrapper.sh share/agent-app/restore-dpkg-wrapper.sh
cp "$EXTRAS/96-dpkg-hold.sh" etc/profile.d/
cp "$EXTRAS/97-dpkg-wrapper-guard.sh" etc/profile.d/
printf 'post-invoke="/data/data/com.termai/files/usr/share/agent-app/restore-dpkg-wrapper.sh"\n' > etc/dpkg/dpkg.cfg

[ "$(head -c 2 bin/dpkg)" = '#!' ] || fail "bin/dpkg is not a script"
[ "$(head -c 4 bin/dpkg-real | od -An -tx1 | tr -d ' \n')" = '7f454c46' ] || fail "bin/dpkg-real is not an ELF binary"
echo "dpkg fix installed: bin/dpkg is the wrapper script, bin/dpkg-real is the stock ELF"

# --- 5. Rezip as the embeddable bootstrap .so ------------------------------
mkdir -p "$(dirname "$OUT")"
rm -f "$OUT"
zip -qr "$OUT" .

# --- 6. Final census on the produced zip -----------------------------------
FINAL=$(python3 -c 'import zipfile,sys; print(len(zipfile.ZipFile(sys.argv[1]).namelist()))' "$OUT")
[ "$FINAL" -eq "$EXPECTED_FINAL_ENTRIES" ] || fail "final zip entries $FINAL != $EXPECTED_FINAL_ENTRIES"
python3 - "$OUT" <<'PYEOF' || fail "final zip missing required entries"
import sys, zipfile
names = set(zipfile.ZipFile(sys.argv[1]).namelist())
for required in ("bin/bash", "bin/dpkg", "bin/dpkg-real", "SYMLINKS.txt",
                 "share/agent-app/dpkg-wrapper.sh",
                 "share/agent-app/restore-dpkg-wrapper.sh",
                 "etc/dpkg/dpkg.cfg",
                 "etc/profile.d/96-dpkg-hold.sh",
                 "etc/profile.d/97-dpkg-wrapper-guard.sh"):
    if required not in names:
        print("missing:", required)
        sys.exit(1)
PYEOF
mkdir "$WORK/verify" && cd "$WORK/verify"
unzip -q -o "$OUT" bin/bash
readelf -d bin/bash | grep -q '/data/data/com.termai/files/usr/lib' \
    || fail "final zip bin/bash RUNPATH wrong"
echo "Custom bootstrap ready: $FINAL entries -> $OUT"
sha256sum "$OUT"
