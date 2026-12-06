#!/usr/bin/env bash
# Retry ONLY dependency resolution failures. Preserve the actual exit status.
# Do not print arguments, environment, credentials or signing information.
set -euo pipefail
if (( $# == 0 )); then exit 2; fi
log="$(mktemp)"
trap 'rm -f "$log"' EXIT
for attempt in 1 2 3; do
  set +e
  "$@" 2>&1 | tee "$log"
  result=${PIPESTATUS[0]}
  set -e
  if (( result == 0 )); then exit 0; fi
  if (( attempt == 3 )) || ! grep -Eiq 'Could not (find|resolve|download) |Could not GET .* (429|502|503|504)|Too Many Requests' "$log"; then
    exit "$result"
  fi
  # A compile, unit-test or signing failure must not be retried as a network problem.
  if grep -Eiq '^e: |Compilation error|There were failing tests|tests? (completed, [1-9][0-9]* failed|failed)|Keystore was tampered|SigningConfig.*missing' "$log"; then exit "$result"; fi
  # Repository authorization failures do not recover with backoff.
  if grep -Eiq 'Received status code (401|403)(:|[[:space:]]|$)' "$log"; then exit "$result"; fi
  echo "Gradle dependency resolution failed; retry $attempt/2"
  sleep "$((attempt * 5))"
done
