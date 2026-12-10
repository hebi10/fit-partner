#!/usr/bin/env bash
set -euo pipefail
: "${JAVA_HOME_17_X64:?JDK17 required}"
export JAVA_HOME="$JAVA_HOME_17_X64"
export PATH="$JAVA_HOME/bin:$PATH"
node server/demo-runtime-profile.mjs &
server_pid=$!
trap 'kill "$server_pid" 2>/dev/null || true; wait "$server_pid" 2>/dev/null || true' EXIT
ready=false
for attempt in $(seq 1 30); do
  if curl -fsS --max-time 2 http://127.0.0.1:8788/healthz >/dev/null; then ready=true; break; fi
  kill -0 "$server_pid"
  sleep 1
done
test "$ready" = true
bash ci/run_gradle_with_backoff.sh :app:connectedDebugAndroidTest -PfpAuthEmulatorTest=true -Pandroid.testInstrumentationRunnerArguments.class=com.haebi.fitpartner.onboarding.FirebaseAuthEmulatorTest,com.haebi.fitpartner.runtime.RuntimeHttpEmulatorTest
