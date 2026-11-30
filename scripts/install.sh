#!/usr/bin/env bash
# Installs the compose-ui-builder command line from this repository's GitHub releases, and nothing
# else: no agent skills, no other tools.
#
#   curl -fsSL https://raw.githubusercontent.com/yschimke/compose-ui-builder/main/scripts/install.sh | bash
#   curl -fsSL …/install.sh | bash -s -- 3.161.0        # a given release instead of the newest
#
# The release's `compose-ui-builder-<version>.tar.gz` is unpacked into
# ${COMPOSE_UI_BUILDER_HOME:-${XDG_DATA_HOME:-~/.local/share}/compose-ui-builder}/<version>/,
# `current` is pointed at it, and ~/.local/bin/compose-ui-builder links to
# `current/bin/compose-ui-builder`. Running it again installs the newest release beside the old one
# and moves the links, which is all `compose-ui-builder self-update` does. Older versions are
# removed once the new one is in place. No shell startup file is touched.
#
# COMPOSE_UI_BUILDER_ARCHIVE=<path/to/compose-ui-builder-<version>.tar.gz> installs that archive
# instead of downloading one (a local build: `./gradlew :ui-builder-cli:distTar`).
#
# Needs curl, tar and Java 21+ (on PATH or JAVA_HOME) to run the editor. The .deb, .dmg and .msi
# desktop installers are the alternative with a bundled Java; they update by installing a newer one.
set -euo pipefail

REPO="yschimke/compose-ui-builder"
NAME="compose-ui-builder"
HOME_DIR="${COMPOSE_UI_BUILDER_HOME:-${XDG_DATA_HOME:-$HOME/.local/share}/$NAME}"
BIN_DIR="${COMPOSE_UI_BUILDER_BIN_DIR:-$HOME/.local/bin}"
ARCHIVE="${COMPOSE_UI_BUILDER_ARCHIVE:-}"
VERSION="${1:-}"

say() { printf '==> %s\n' "$*" >&2; }
die() { printf 'error: %s\n' "$*" >&2; exit 1; }

command -v tar >/dev/null || die "tar is required"

if [[ -n "$ARCHIVE" ]]; then
  [[ -f "$ARCHIVE" ]] || die "no archive at $ARCHIVE"
  if [[ -z "$VERSION" ]]; then
    VERSION="$(basename "$ARCHIVE")"
    VERSION="${VERSION#"$NAME"-}"
    VERSION="${VERSION%.tar.gz}"
  fi
else
  command -v curl >/dev/null || die "curl is required"
  if [[ -z "$VERSION" ]]; then
    # The newest published release: GitHub redirects releases/latest to its tag.
    latest="$(curl -fsSLo /dev/null -w '%{url_effective}' "https://github.com/$REPO/releases/latest")" \
      || die "could not reach github.com to find the newest release"
    VERSION="${latest##*/}"
  fi
fi
VERSION="${VERSION#v}"
[[ "$VERSION" =~ ^[0-9]+\.[0-9]+\.[0-9]+([.-].+)?$ ]] || die "not a release version: '$VERSION'"

target="$HOME_DIR/$VERSION"
if [[ -x "$target/bin/$NAME" && -z "$ARCHIVE" ]]; then
  say "$NAME $VERSION is already installed"
else
  asset="$NAME-$VERSION.tar.gz"
  tmp="$(mktemp -d)"
  trap 'rm -rf "$tmp"' EXIT
  if [[ -n "$ARCHIVE" ]]; then
    say "installing $ARCHIVE"
    cp "$ARCHIVE" "$tmp/$asset"
  else
    url="https://github.com/$REPO/releases/download/v$VERSION/$asset"
    say "downloading $url"
    curl -fSL --progress-bar -o "$tmp/$asset" "$url" || die "no $asset in release v$VERSION"
  fi
  mkdir -p "$tmp/unpacked"
  tar -xzf "$tmp/$asset" -C "$tmp/unpacked"
  unpacked="$(find "$tmp/unpacked" -mindepth 1 -maxdepth 1 -type d | head -n 1)"
  [[ -n "$unpacked" && -x "$unpacked/bin/$NAME" ]] || die "$asset has no bin/$NAME"
  mkdir -p "$HOME_DIR"
  rm -rf "$target"
  mv "$unpacked" "$target"
fi

ln -sfn "$VERSION" "$HOME_DIR/current"
mkdir -p "$BIN_DIR"
ln -sfn "$HOME_DIR/current/bin/$NAME" "$BIN_DIR/$NAME"

# Keep only the version just installed.
for old in "$HOME_DIR"/*/; do
  old="${old%/}"
  [[ "$(basename "$old")" == "$VERSION" || "$(basename "$old")" == current ]] && continue
  [[ -x "$old/bin/$NAME" ]] && rm -rf "$old"
done

say "installed $NAME $VERSION: $BIN_DIR/$NAME"

# The start script runs JAVA_HOME's java, else the one on PATH; the editor's classes need 21.
java_bin="java"
[[ -n "${JAVA_HOME:-}" ]] && java_bin="$JAVA_HOME/bin/java"
java_major="$("$java_bin" -version 2>&1 | sed -n 's/.*version "\([0-9]*\).*/\1/p' | head -n 1 || true)"
if [[ -z "$java_major" ]]; then
  say "warning: no Java found; $NAME needs Java 21 or newer (on PATH, or set JAVA_HOME)"
elif (( java_major < 21 )); then
  say "warning: $NAME needs Java 21 or newer, and $java_bin is Java $java_major; set JAVA_HOME"
fi

case ":$PATH:" in
  *":$BIN_DIR:"*) ;;
  *) say "add $BIN_DIR to your PATH to run it as $NAME" ;;
esac
say "open the editor with: $NAME open [design.uid], or a Gradle project with: $NAME open <project-dir>"
say "update with: $NAME self-update"
