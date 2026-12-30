#!/usr/bin/env bash
# Baut App und Daemon in der Version aus Cargo.toml, signiert sie und lädt sie hoch.
#
#   release/release.sh                      nur bauen, Ergebnis in release/dist
#   release/release.sh user@host:/pfad      zusätzlich per rsync hochladen
#
# Schlüssel liegen außerhalb des Repos in ~/.config/tinyeq-release (unbedingt sichern!).
set -euo pipefail
cd "$(dirname "$0")/.."
keys=${TINYEQ_KEYS:-$HOME/.config/tinyeq-release}
version=$(sed -n 's/^version = "\(.*\)"/\1/p' Cargo.toml | head -1)
dist=release/dist
rm -rf "$dist" && mkdir -p "$dist"

cargo test --locked

docker build -q -t tinyeq-build release
mkdir -p target/debian "$HOME/.cargo/registry"
docker run --rm -u "$(id -u):$(id -g)" -e CARGO_HOME=/cargo -e CARGO_TARGET_DIR=/src/target/debian \
    -v "$PWD:/src" -v "$HOME/.cargo/registry:/cargo/registry" tinyeq-build cargo build --release --locked
daemon=tinyeq-$version-x86_64
cp target/debian/release/tinyeq "$dist/$daemon"

gradle=$(command -v gradle || ls -d ~/.gradle/wrapper/dists/gradle-8.11.1-bin/*/gradle-8.11.1/bin/gradle | head -1)
(cd android && "$gradle" -q testReleaseUnitTest assembleRelease)
apk=tinyeq-$version.apk
# Ohne keystore.properties hieße die Datei app-release-unsigned.apk und das cp scheitert.
cp android/app/build/outputs/apk/release/app-release.apk "$dist/$apk"

sha() { sha256sum "$1" | cut -d' ' -f1; }
cat > "$dist/manifest.json" <<JSON
{
  "version": "$version",
  "apk": { "file": "$apk", "sha256": "$(sha "$dist/$apk")" },
  "daemon": { "x86_64": { "file": "$daemon", "sha256": "$(sha "$dist/$daemon")" } }
}
JSON
openssl pkeyutl -sign -rawin -inkey "$keys/update.key" -in "$dist/manifest.json" -out "$dist/manifest.json.sig"
sed "s|@URL@|$(cat release/url)|" release/install.sh > "$dist/install.sh"
cp avahi/tinyeq.service "$dist/"
echo "Fertig: $dist (Version $version)"

if [ $# -gt 0 ]; then
    # Erst die Dateien, dann das Manifest, damit nie auf etwas Fehlendes verwiesen wird.
    rsync -t --chmod=F644 --exclude 'manifest.json*' "$dist"/* "$1/"
    rsync -t --chmod=F644 "$dist"/manifest.json.sig "$dist"/manifest.json "$1/"
    echo "Hochgeladen nach $1"
fi
