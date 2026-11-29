#!/bin/bash
# Fetch the vendor TikTok APKs the fixture tests read, from the machine that keeps them.
#
#   scripts/fetch-fixtures.sh [-h host] [-d dir]
#
# Prints the folder to point HUSHFEED_FIXTURE_DIR at. The APKs are hundreds of megabytes each and
# are not in the repository, so a machine without them skips every fixture test and reports green:
# a run that says "69 skipped" proved nothing about the build.
#
# The folder on the host holds one APK per declared build, named the way Fixtures.apkOf reads it
# (`tiktok-<version>.apk`), plus a `lite` subfolder with TikTok Lite's.
set -u
HOST=linux-mliem
DIR=${HUSHFEED_FIXTURE_DIR:-$HOME/.cache/hushfeed-fixtures}
while getopts "h:d:" opt; do
    case $opt in
        h) HOST=$OPTARG ;;
        d) DIR=$OPTARG ;;
        *) exit 2 ;;
    esac
done
mkdir -p "$DIR" || exit 1
if ! rsync -a --partial --inplace "$HOST:hushfeed-fixtures/" "$DIR/"; then
    echo "FAIL: could not fetch the fixtures from $HOST." >&2
    exit 1
fi
if ! ls "$DIR"/*.apk >/dev/null 2>&1; then
    echo "FAIL: $DIR holds no APK after the fetch." >&2
    exit 1
fi
echo "$DIR"
