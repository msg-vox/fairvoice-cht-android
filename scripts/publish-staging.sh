#!/usr/bin/env bash
#
# Upload a release APK to the staging server over SSH, renaming it with an
# auto-incrementing version number so that Obtainium on testers' devices
# detects every upload as a new version.
#
# The counter is stored as a plain integer in staging/last_version.txt
# (created with 0 on first run) and the uploaded file is named:
#
#   cht-android-<flavor>-0.0.<counter>.apk
#
# Old APK files are kept on the server; Obtainium picks the highest version.
# The counter is only incremented after a successful upload.
#
# Usage:
#   scripts/publish-staging.sh <apk-file> <flavor> <ssh-target> <remote-dir>
#
# Normally invoked through the Makefile, e.g.:
#   make org=fairvoice flavor=fairvoice assemble publish-staging

set -euo pipefail

die() { echo "ERROR: $*" >&2; exit 1; }

APK_FILE="${1:-}"
FLAVOR="${2:-}"
SSH_TARGET="${3:-}"
REMOTE_DIR="${4:-}"

[ -n "${APK_FILE}" ] && [ -n "${FLAVOR}" ] && [ -n "${SSH_TARGET}" ] && [ -n "${REMOTE_DIR}" ] \
	|| die "Usage: $0 <apk-file> <flavor> <ssh-target> <remote-dir>"
[ -f "${APK_FILE}" ] || die "APK not found: ${APK_FILE}"

VERSION_FILE="staging/last_version.txt"
mkdir -p staging
[ -f "${VERSION_FILE}" ] || echo 0 > "${VERSION_FILE}"

LAST_VERSION="$(tr -d '[:space:]' < "${VERSION_FILE}")"
[[ "${LAST_VERSION}" =~ ^[0-9]+$ ]] \
	|| die "Invalid counter in ${VERSION_FILE}: '${LAST_VERSION}' (expected a plain integer)"

NEXT_VERSION=$((LAST_VERSION + 1))
VERSION="0.0.${NEXT_VERSION}"
REMOTE_FILE="${REMOTE_DIR%/}/cht-android-${FLAVOR}-${VERSION}.apk"

echo "Uploading ${APK_FILE}"
echo "       to ${SSH_TARGET}:${REMOTE_FILE} (version ${VERSION})"

ssh "${SSH_TARGET}" "mkdir -p '${REMOTE_DIR}'"
scp "${APK_FILE}" "${SSH_TARGET}:${REMOTE_FILE}"

echo "${NEXT_VERSION}" > "${VERSION_FILE}"
echo "Done. Counter incremented to ${NEXT_VERSION} in ${VERSION_FILE}"
