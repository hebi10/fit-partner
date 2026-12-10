#!/usr/bin/env bash
# Retry only known dependency-download throttling or the pinned KSP artifact lookup failure.
# Never retry compiler, lint or instrumentation assertion failures.
set -euo pipefail
log="$(mktemp)"
trap 'rm -f "$log"' EXIT
ksp_version="$(sed -nE 's/^ksp = "([0-9]+\.[0-9]+\.[0-9]+)"$/\1/p' gradle/libs.versions.toml)"
retryable_dependency_error() {
  if grep -Eqi 'Received status code 429|HTTP[^[:alnum:]]+429|Too Many Requests' "$log"; then return 0; fi
  [[ -n "$ksp_version" ]] && grep -Fq "Plugin [id: 'com.google.devtools.ksp', version: '$ksp_version'" "$log" &&
    { grep -Fq "could not resolve plugin artifact 'com.google.devtools.ksp:com.google.devtools.ksp.gradle.plugin:$ksp_version'" "$log" ||
      grep -Fq "could not resolve plugin artifact 'com.google.devtools.ksp:symbol-processing-gradle-plugin:$ksp_version'" "$log"; }
}
for attempt in 1 2 3; do
  if ./gradlew --no-daemon "$@" 2>&1 | tee "$log"; then
    exit 0
  else
    statuses=("${PIPESTATUS[@]}")
    status="${statuses[0]}"
    if [[ "${statuses[1]}" != 0 ]]; then
      exit "${statuses[1]}"
    fi
    if [[ "$status" == 0 ]]; then exit 1; fi
  fi
  if [[ "$attempt" == 3 ]] || ! retryable_dependency_error; then
    exit "$status"
  fi
  # Gradle output may omit Retry-After. Back off instead of immediate repeats.
  echo "Dependency repository lookup failed; retry after $((attempt * 60)) seconds."
  sleep "$((attempt * 60))"
done
exit 1
