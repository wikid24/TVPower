#!/usr/bin/env bash
# Builds the macOS Universal `.app` bundle, ad-hoc signs it (required on Apple Silicon),
# packages a drag-to-Applications `.dmg`, and builds a standalone CLI `.tar.gz`.
#
# Usage:
#   ./packaging/build-macos-packages.sh <version> <universal-binary-path> <out-dir>

set -euo pipefail

VERSION="${1:?Usage: $0 <version> <universal-binary> <out-dir>}"
VERSION="${VERSION#v}"
BIN_PATH="${2:?Usage: $0 <version> <universal-binary> <out-dir>}"
OUT_DIR="${3:?Usage: $0 <version> <universal-binary> <out-dir>}"

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
mkdir -p "${OUT_DIR}"
OUT_DIR="$(cd "${OUT_DIR}" && pwd)"

WORK_DIR="$(mktemp -d "${TMPDIR:-/tmp}/tvpower-macos-pkg.XXXXXX")"
trap 'rm -rf "${WORK_DIR}"' EXIT

APP_NAME="TVPower Server.app"
APP_DIR="${WORK_DIR}/dmg-stage/${APP_NAME}"
mkdir -p "${APP_DIR}/Contents/MacOS" "${APP_DIR}/Contents/Resources"

cp "${BIN_PATH}" "${APP_DIR}/Contents/MacOS/tvpower-server"
chmod 0755 "${APP_DIR}/Contents/MacOS/tvpower-server"

# Optional AppIcon.icns generation from packaging/tvpower-server.svg when tools are available
ICON_PLIST_ENTRY=""
SVG_SRC="${SCRIPT_DIR}/tvpower-server.svg"
if [ -f "${SVG_SRC}" ] && command -v sips >/dev/null 2>&1 && command -v iconutil >/dev/null 2>&1; then
  BASE_PNG="${WORK_DIR}/icon-base.png"
  if command -v rsvg-convert >/dev/null 2>&1; then
    rsvg-convert -w 1024 -h 1024 "${SVG_SRC}" -o "${BASE_PNG}" || true
  elif command -v qlmanage >/dev/null 2>&1; then
    # Bound qlmanage runtime on headless CI so it can never hang waiting for WindowServer
    qlmanage -t -s 1024 -o "${WORK_DIR}" "${SVG_SRC}" >/dev/null 2>&1 &
    QL_PID=$!
    for _ in 1 2 3 4 5 6 7 8 9 10; do
      kill -0 "${QL_PID}" 2>/dev/null || break
      sleep 1
    done
    kill -9 "${QL_PID}" 2>/dev/null || true
    wait "${QL_PID}" 2>/dev/null || true
    if [ -f "${WORK_DIR}/tvpower-server.svg.png" ]; then
      mv "${WORK_DIR}/tvpower-server.svg.png" "${BASE_PNG}"
    fi
  fi
  if [ -f "${BASE_PNG}" ]; then
    ICONSET="${WORK_DIR}/AppIcon.iconset"
    mkdir -p "${ICONSET}"
    for sz in 16 32 128 256 512; do
      sz2=$((sz * 2))
      sips -z "${sz}" "${sz}" "${BASE_PNG}" --out "${ICONSET}/icon_${sz}x${sz}.png" >/dev/null 2>&1 || true
      sips -z "${sz2}" "${sz2}" "${BASE_PNG}" --out "${ICONSET}/icon_${sz}x${sz}@2x.png" >/dev/null 2>&1 || true
    done
    if iconutil -c icns "${ICONSET}" -o "${APP_DIR}/Contents/Resources/AppIcon.icns" >/dev/null 2>&1; then
      ICON_PLIST_ENTRY="    <key>CFBundleIconFile</key>
    <string>AppIcon</string>"
    fi
  fi
fi

cat > "${APP_DIR}/Contents/Info.plist" <<EOF
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
    <key>CFBundleDevelopmentRegion</key>
    <string>en</string>
    <key>CFBundleDisplayName</key>
    <string>TVPower Server</string>
    <key>CFBundleExecutable</key>
    <string>tvpower-server</string>
    <key>CFBundleIdentifier</key>
    <string>com.nic.tvpower.server</string>
    <key>CFBundleInfoDictionaryVersion</key>
    <string>6.0</string>
    <key>CFBundleName</key>
    <string>TVPower Server</string>
    <key>CFBundlePackageType</key>
    <string>APPL</string>
    <key>CFBundleShortVersionString</key>
    <string>${VERSION}</string>
    <key>CFBundleVersion</key>
    <string>${VERSION}</string>
${ICON_PLIST_ENTRY}
    <key>LSMinimumSystemVersion</key>
    <string>11.0</string>
    <key>LSUIElement</key>
    <true/>
    <key>NSHighResolutionCapable</key>
    <true/>
    <key>NSAppleEventsUsageDescription</key>
    <string>TV Power PC Server uses Apple Events only when you explicitly trigger Shutdown or Restart from your phone.</string>
    <key>NSLocalNetworkUsageDescription</key>
    <string>TV Power PC Server listens on your local Wi-Fi network so the TV Power Android app can discover and control this Mac.</string>
</dict>
</plist>
EOF

# Ad-hoc inside-out code signing (required on Apple Silicon; avoids deprecated --deep on signing)
codesign --force --sign - "${APP_DIR}/Contents/MacOS/tvpower-server"
codesign --force --sign - "${APP_DIR}"
codesign --verify --deep --strict "${APP_DIR}"

# Drag-to-Applications DMG (retry loop avoids intermittent macOS Spotlight/XProtect Resource busy races)
ln -s /Applications "${WORK_DIR}/dmg-stage/Applications"
DMG_OUT="${OUT_DIR}/TVPower-Server-${VERSION}-macos-universal.dmg"
rm -f "${DMG_OUT}"
DMG_OK=0
for attempt in 1 2 3 4 5; do
  if hdiutil create \
    -volname "TVPower Server ${VERSION}" \
    -srcfolder "${WORK_DIR}/dmg-stage" \
    -ov \
    -format UDZO \
    "${DMG_OUT}"; then
    DMG_OK=1
    break
  fi
  echo "hdiutil create attempt ${attempt} failed — retrying in 3s..."
  rm -f "${DMG_OUT}"
  sleep 3
done
if [ "${DMG_OK}" -ne 1 ]; then
  echo "ERROR: hdiutil create failed after 5 attempts" >&2
  exit 1
fi

# Standalone universal CLI tarball (for headless / terminal / Homebrew usage)
TAR_STAGE="${WORK_DIR}/tar-stage"
mkdir -p "${TAR_STAGE}"
cp "${BIN_PATH}" "${TAR_STAGE}/tvpower-server"
chmod 0755 "${TAR_STAGE}/tvpower-server"
codesign --force --sign - "${TAR_STAGE}/tvpower-server"
TAR_OUT="${OUT_DIR}/tvpower-server-macos-universal-${VERSION}.tar.gz"
COPYFILE_DISABLE=1 tar -C "${TAR_STAGE}" -czf "${TAR_OUT}" tvpower-server

echo "Built macOS packages:"
ls -lh "${DMG_OUT}" "${TAR_OUT}"
