#!/usr/bin/env bash
# Builds native Linux installable packages for TV Power PC Server:
#   - Ubuntu / Debian / Mint / Pop!_OS: .deb
#   - Arch / Manjaro / EndeavourOS:     .pkg.tar.zst (pacman -U)
#   - Fedora / openSUSE / RHEL:         .rpm
#   - Universal portable (no root):     .AppImage
#
# Usage: ./packaging/build-linux-packages.sh <version> <binary-path> <out-dir>

set -euo pipefail

VERSION="${1:?Usage: build-linux-packages.sh <version> <binary-path> <out-dir>}"
BIN_PATH="$(realpath "${2:?Missing binary path}")"
OUT_DIR="$(mkdir -p "${3:?Missing output dir}" && realpath "$3")"
PKG_DIR="$(cd "$(dirname "$0")" && pwd)"
WORK_DIR="$(mktemp -d)"
trap 'rm -rf "$WORK_DIR"' EXIT

# Normalize version (strip leading 'v' if passed from git tag)
VERSION="${VERSION#v}"

echo "Building TV Power PC Server v${VERSION} Linux packages into ${OUT_DIR}..."

# ============================================================================
# 1. Debian / Ubuntu (.deb)
# ============================================================================
DEB_ROOT="${WORK_DIR}/deb"
mkdir -p \
  "${DEB_ROOT}/DEBIAN" \
  "${DEB_ROOT}/usr/bin" \
  "${DEB_ROOT}/usr/share/applications" \
  "${DEB_ROOT}/usr/share/icons/hicolor/scalable/apps" \
  "${DEB_ROOT}/lib/udev/rules.d" \
  "${DEB_ROOT}/usr/lib/modules-load.d" \
  "${DEB_ROOT}/lib/systemd/system"

install -m755 "${BIN_PATH}" "${DEB_ROOT}/usr/bin/tvpower-server"
install -m644 "${PKG_DIR}/tvpower-server.desktop" "${DEB_ROOT}/usr/share/applications/tvpower-server.desktop"
install -m644 "${PKG_DIR}/tvpower-server.svg" "${DEB_ROOT}/usr/share/icons/hicolor/scalable/apps/tvpower-server.svg"
install -m644 "${PKG_DIR}/99-tvpower-uinput.rules" "${DEB_ROOT}/lib/udev/rules.d/99-tvpower-uinput.rules"
install -m644 "${PKG_DIR}/tvpower-uinput.conf" "${DEB_ROOT}/usr/lib/modules-load.d/tvpower-uinput.conf"
install -m644 "${PKG_DIR}/tvpower-server.service" "${DEB_ROOT}/lib/systemd/system/tvpower-server.service"

INSTALLED_KB="$(du -sk "${DEB_ROOT}/usr" "${DEB_ROOT}/lib" | awk '{s+=$1} END {print s}')"
cat > "${DEB_ROOT}/DEBIAN/control" <<EOF
Package: tvpower-server
Version: ${VERSION}
Section: utils
Priority: optional
Architecture: amd64
Installed-Size: ${INSTALLED_KB}
Maintainer: TV Power Contributors <https://github.com/wikid24/TVPower>
Homepage: https://github.com/wikid24/TVPower
Recommends: libayatana-appindicator3-1 | libappindicator3-1, libnotify-bin, libxtst6, playerctl, pulseaudio-utils | pipewire-pulse, wl-clipboard | xclip
Description: TV Power Wi-Fi PC Mouse & Keyboard Server
 Lightweight native companion server that lets the TV Power Android app
 control your Linux PC's mouse and keyboard over Wi-Fi with sub-millisecond
 UDP pointer latency. Works on Wayland, X11, and display-manager login screens.
EOF

cat > "${DEB_ROOT}/DEBIAN/postinst" <<'EOF'
#!/bin/sh
set -e
if command -v modprobe >/dev/null 2>&1; then
  modprobe uinput >/dev/null 2>&1 || true
fi
if command -v udevadm >/dev/null 2>&1; then
  udevadm control --reload-rules >/dev/null 2>&1 || true
  udevadm trigger --subsystem-match=misc --sysname-match=uinput >/dev/null 2>&1 || true
fi
if command -v systemctl >/dev/null 2>&1 && [ -d /run/systemd/system ]; then
  systemctl daemon-reload >/dev/null 2>&1 || true
  systemctl try-restart tvpower-server.service >/dev/null 2>&1 || true
fi
if command -v gtk-update-icon-cache >/dev/null 2>&1; then
  gtk-update-icon-cache -q -t -f /usr/share/icons/hicolor >/dev/null 2>&1 || true
fi
EOF
chmod 755 "${DEB_ROOT}/DEBIAN/postinst"

cat > "${DEB_ROOT}/DEBIAN/prerm" <<'EOF'
#!/bin/sh
set -e
if [ "$1" = "remove" ] && command -v systemctl >/dev/null 2>&1 && [ -d /run/systemd/system ]; then
  systemctl stop tvpower-server.service >/dev/null 2>&1 || true
  systemctl disable tvpower-server.service >/dev/null 2>&1 || true
fi
EOF
chmod 755 "${DEB_ROOT}/DEBIAN/prerm"

cat > "${DEB_ROOT}/DEBIAN/postrm" <<'EOF'
#!/bin/sh
set -e
if command -v systemctl >/dev/null 2>&1 && [ -d /run/systemd/system ]; then
  systemctl daemon-reload >/dev/null 2>&1 || true
fi
EOF
chmod 755 "${DEB_ROOT}/DEBIAN/postrm"

DEB_OUT="${OUT_DIR}/tvpower-server_${VERSION}_amd64.deb"
dpkg-deb --root-owner-group --build "${DEB_ROOT}" "${DEB_OUT}"
echo "  -> Built ${DEB_OUT}"

# ============================================================================
# 2. Arch Linux / Manjaro / EndeavourOS (.pkg.tar.zst)
# ============================================================================
ARCH_ROOT="${WORK_DIR}/arch"
mkdir -p \
  "${ARCH_ROOT}/usr/bin" \
  "${ARCH_ROOT}/usr/share/applications" \
  "${ARCH_ROOT}/usr/share/icons/hicolor/scalable/apps" \
  "${ARCH_ROOT}/usr/lib/udev/rules.d" \
  "${ARCH_ROOT}/usr/lib/modules-load.d" \
  "${ARCH_ROOT}/usr/lib/systemd/system"

install -m755 "${BIN_PATH}" "${ARCH_ROOT}/usr/bin/tvpower-server"
install -m644 "${PKG_DIR}/tvpower-server.desktop" "${ARCH_ROOT}/usr/share/applications/tvpower-server.desktop"
install -m644 "${PKG_DIR}/tvpower-server.svg" "${ARCH_ROOT}/usr/share/icons/hicolor/scalable/apps/tvpower-server.svg"
install -m644 "${PKG_DIR}/99-tvpower-uinput.rules" "${ARCH_ROOT}/usr/lib/udev/rules.d/99-tvpower-uinput.rules"
install -m644 "${PKG_DIR}/tvpower-uinput.conf" "${ARCH_ROOT}/usr/lib/modules-load.d/tvpower-uinput.conf"
install -m644 "${PKG_DIR}/tvpower-server.service" "${ARCH_ROOT}/usr/lib/systemd/system/tvpower-server.service"

ARCH_SIZE="$(du -sb "${ARCH_ROOT}/usr" | awk '{print $1}')"
BUILD_DATE="$(date +%s)"

cat > "${ARCH_ROOT}/.PKGINFO" <<EOF
pkgname = tvpower-server
pkgbase = tvpower-server
pkgver = ${VERSION}-1
pkgdesc = Lightweight native Wi-Fi PC Mouse & Keyboard companion server for the TV Power Android app
url = https://github.com/wikid24/TVPower
builddate = ${BUILD_DATE}
packager = TV Power CI <https://github.com/wikid24/TVPower>
size = ${ARCH_SIZE}
arch = x86_64
license = AGPL-3.0-or-later
optdepend = libayatana-appindicator: system tray icon support
optdepend = libxtst: zero-admin X11 input fallback when /dev/uinput is unavailable
optdepend = libnotify: desktop notifications for 6-digit pairing PINs and file transfers
optdepend = playerctl: PC Now Playing media metadata support
optdepend = pipewire-pulse: PC audio output switching and volume control
optdepend = wl-clipboard: Wayland clipboard sharing support
optdepend = xclip: X11 clipboard sharing support
EOF

cat > "${ARCH_ROOT}/.INSTALL" <<'EOF'
post_install() {
  modprobe uinput >/dev/null 2>&1 || true
  udevadm control --reload-rules >/dev/null 2>&1 || true
  udevadm trigger --subsystem-match=misc --sysname-match=uinput >/dev/null 2>&1 || true
  systemctl daemon-reload >/dev/null 2>&1 || true
  echo "==> TV Power PC Server installed."
  echo "==> Launch 'TV Power PC Server' from your app menu, or enable login-screen support with:"
  echo "    sudo systemctl enable --now tvpower-server.service"
}
post_upgrade() {
  post_install
  systemctl try-restart tvpower-server.service >/dev/null 2>&1 || true
}
pre_remove() {
  systemctl disable --now tvpower-server.service >/dev/null 2>&1 || true
}
EOF

ARCH_OUT="${OUT_DIR}/tvpower-server-${VERSION}-1-x86_64.pkg.tar.zst"
(
  cd "${ARCH_ROOT}"
  tar --owner=0 --group=0 -cf - .PKGINFO .INSTALL usr | zstd -19 -q -o "${ARCH_OUT}"
)
echo "  -> Built ${ARCH_OUT}"

# ============================================================================
# 3. Fedora / openSUSE / RHEL (.rpm)
# ============================================================================
if command -v rpmbuild >/dev/null 2>&1; then
  RPM_TOP="${WORK_DIR}/rpmbuild"
  mkdir -p "${RPM_TOP}"/{BUILD,RPMS,SOURCES,SPECS,SRPMS}
  cp "${BIN_PATH}" "${RPM_TOP}/SOURCES/tvpower-server"
  cp "${PKG_DIR}/tvpower-server.desktop" "${RPM_TOP}/SOURCES/"
  cp "${PKG_DIR}/tvpower-server.svg" "${RPM_TOP}/SOURCES/"
  cp "${PKG_DIR}/99-tvpower-uinput.rules" "${RPM_TOP}/SOURCES/"
  cp "${PKG_DIR}/tvpower-uinput.conf" "${RPM_TOP}/SOURCES/"
  cp "${PKG_DIR}/tvpower-server.service" "${RPM_TOP}/SOURCES/"

  cat > "${RPM_TOP}/SPECS/tvpower-server.spec" <<EOF
%global debug_package %{nil}
Name:           tvpower-server
Version:        ${VERSION}
Release:        1
Summary:        TV Power Wi-Fi PC Mouse & Keyboard Server
License:        AGPL-3.0-or-later
URL:            https://github.com/wikid24/TVPower
BuildArch:      x86_64
Recommends:     libayatana-appindicator-gtk3, libXtst, libnotify, playerctl, pulseaudio-utils, wl-clipboard, xclip

%description
Lightweight native companion server that lets the TV Power Android app control
your Linux PC's mouse and keyboard over Wi-Fi with sub-millisecond UDP pointer
latency. Works on Wayland, X11, and display-manager login screens.

%install
install -Dm755 %{_sourcedir}/tvpower-server %{buildroot}/usr/bin/tvpower-server
install -Dm644 %{_sourcedir}/tvpower-server.desktop %{buildroot}/usr/share/applications/tvpower-server.desktop
install -Dm644 %{_sourcedir}/tvpower-server.svg %{buildroot}/usr/share/icons/hicolor/scalable/apps/tvpower-server.svg
install -Dm644 %{_sourcedir}/99-tvpower-uinput.rules %{buildroot}/usr/lib/udev/rules.d/99-tvpower-uinput.rules
install -Dm644 %{_sourcedir}/tvpower-uinput.conf %{buildroot}/usr/lib/modules-load.d/tvpower-uinput.conf
install -Dm644 %{_sourcedir}/tvpower-server.service %{buildroot}/usr/lib/systemd/system/tvpower-server.service

%post
modprobe uinput >/dev/null 2>&1 || true
udevadm control --reload-rules >/dev/null 2>&1 || true
udevadm trigger --subsystem-match=misc --sysname-match=uinput >/dev/null 2>&1 || true
systemctl daemon-reload >/dev/null 2>&1 || true
systemctl try-restart tvpower-server.service >/dev/null 2>&1 || true

%preun
if [ \$1 -eq 0 ]; then
  systemctl disable --now tvpower-server.service >/dev/null 2>&1 || true
fi

%postun
systemctl daemon-reload >/dev/null 2>&1 || true

%files
/usr/bin/tvpower-server
/usr/share/applications/tvpower-server.desktop
/usr/share/icons/hicolor/scalable/apps/tvpower-server.svg
/usr/lib/udev/rules.d/99-tvpower-uinput.rules
/usr/lib/modules-load.d/tvpower-uinput.conf
/usr/lib/systemd/system/tvpower-server.service
EOF

  rpmbuild --define "_topdir ${RPM_TOP}" -bb "${RPM_TOP}/SPECS/tvpower-server.spec"
  RPM_BUILT="$(find "${RPM_TOP}/RPMS" -name '*.rpm' | head -n1)"
  RPM_OUT="${OUT_DIR}/tvpower-server-${VERSION}-1.x86_64.rpm"
  cp "${RPM_BUILT}" "${RPM_OUT}"
  echo "  -> Built ${RPM_OUT}"
else
  if [ "${CI:-}" = "true" ] || [ "${STRICT_PACKAGES:-}" = "1" ]; then
    echo "ERROR: rpmbuild not installed in CI/strict mode" >&2
    exit 1
  fi
  echo "  !! Skipping .rpm (rpmbuild not installed)"
fi

# ============================================================================
# 4. Universal Portable Linux AppImage (.AppImage)
# ============================================================================
APPDIR="${WORK_DIR}/TVPowerServer.AppDir"
mkdir -p "${APPDIR}/usr/bin" "${APPDIR}/usr/share/icons/hicolor/scalable/apps"
install -m755 "${BIN_PATH}" "${APPDIR}/usr/bin/tvpower-server"
install -m644 "${PKG_DIR}/tvpower-server.svg" "${APPDIR}/tvpower-server.svg"
install -m644 "${PKG_DIR}/tvpower-server.svg" "${APPDIR}/usr/share/icons/hicolor/scalable/apps/tvpower-server.svg"

cat > "${APPDIR}/tvpower-server.desktop" <<'EOF'
[Desktop Entry]
Type=Application
Name=TV Power PC Server
Comment=Control your PC mouse and keyboard over Wi-Fi from the TV Power Android app
Exec=tvpower-server
Icon=tvpower-server
Terminal=false
Categories=Utility;Network;
EOF

cat > "${APPDIR}/AppRun" <<'EOF'
#!/bin/sh
HERE="$(dirname "$(readlink -f "$0")")"
exec "${HERE}/usr/bin/tvpower-server" "$@"
EOF
chmod 755 "${APPDIR}/AppRun"

APPIMAGETOOL="${WORK_DIR}/appimagetool"
APPIMAGETOOL_URL="https://github.com/AppImage/appimagetool/releases/download/1.9.1/appimagetool-x86_64.AppImage"
APPIMAGETOOL_SHA256="ed4ce84f0d9caff66f50bcca6ff6f35aae54ce8135408b3fa33abfc3cb384eb0"
APPIMAGETOOL_EXTRACT_FLAG=""
if command -v appimagetool >/dev/null 2>&1; then
  APPIMAGETOOL="$(command -v appimagetool)"
elif command -v curl >/dev/null 2>&1; then
  curl -fsSL -o "${APPIMAGETOOL}" "${APPIMAGETOOL_URL}"
  echo "${APPIMAGETOOL_SHA256}  ${APPIMAGETOOL}" | sha256sum -c -
  chmod +x "${APPIMAGETOOL}"
  APPIMAGETOOL_EXTRACT_FLAG="--appimage-extract-and-run"
fi

if [ -x "${APPIMAGETOOL}" ]; then
  APPIMAGE_OUT="${OUT_DIR}/TVPower-Server-${VERSION}-x86_64.AppImage"
  if [ -n "${APPIMAGETOOL_EXTRACT_FLAG}" ]; then
    ARCH=x86_64 "${APPIMAGETOOL}" "${APPIMAGETOOL_EXTRACT_FLAG}" "${APPDIR}" "${APPIMAGE_OUT}"
  else
    ARCH=x86_64 "${APPIMAGETOOL}" "${APPDIR}" "${APPIMAGE_OUT}"
  fi
  echo "  -> Built ${APPIMAGE_OUT}"
else
  if [ "${CI:-}" = "true" ] || [ "${STRICT_PACKAGES:-}" = "1" ]; then
    echo "ERROR: appimagetool unavailable in CI/strict mode" >&2
    exit 1
  fi
  echo "  !! Skipping .AppImage (appimagetool unavailable)"
fi

echo "Done! Generated Linux packages:"
ls -lh "${OUT_DIR}"
