#!/usr/bin/env bash
# Retry only known dependency-download throttling, never application/test failures.
set -euo pipefail
log="$(mktemp)"
trap 'rm -f "$log"' EXIT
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
  if [[ "$attempt" == 3 ]] || ! grep -Eqi 'Received status code 429|HTTP[^[:alnum:]]+429|Too Many Requests' "$log"; then
    exit "$status"
  fi
  # Gradle output may omit Retry-After. Back off instead of immediate repeats.
  echo "Dependency repository throttled; retry after $((attempt * 60)) seconds."
  sleep "$((attempt * 60))"
done
exit 1
