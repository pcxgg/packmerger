#!/usr/bin/env bash
# Runs a build command once more, after 60 s, when it failed and its output mentions HTTP 429 (Too
# Many Requests): Maven Central and the Gradle Plugin Portal sometimes answer that to a fresh
# runner. Used where a build fetches from them directly, i.e. without the repo.pcx.sh read token
# (its caches never answer 429). Any other failure is reported at once.
#   .github/scripts/retry_429.sh ./gradlew build -Pe2eKit=false
set -uo pipefail

log="$(mktemp)"
trap 'rm -f "$log"' EXIT

"$@" 2>&1 | tee "$log"
status=${PIPESTATUS[0]}
if [ "$status" -ne 0 ] && grep -qE 'Received status code 429' "$log"; then
  echo "::warning title=HTTP 429::a repository answered 429 (Too Many Requests); trying again in 60 s"
  sleep 60
  "$@"
  status=$?
fi
exit "$status"
