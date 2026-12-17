#!/usr/bin/env sh
# Prints the release version: the pushed tag without its "v", else cinelite.version from gradle.properties.
case "${GITHUB_REF:-}" in
  refs/tags/v*) echo "${GITHUB_REF#refs/tags/v}" ;;
  *) sed -n 's/^cinelite.version=//p' "$(dirname "$0")/../gradle.properties" ;;
esac
