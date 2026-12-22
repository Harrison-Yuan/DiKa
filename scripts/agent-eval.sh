#!/usr/bin/env bash
# Runs the voice agent's eval set (app/src/test/kotlin/com/dika/app/agent/AgentEvalCases.kt)
# against a REAL model and prints a per-case verdict. Costs tokens; run it by hand before a
# release, never in CI.
#
#   DEEPSEEK_API_KEY=sk-... ./scripts/agent-eval.sh
#   DEEPSEEK_API_KEY=sk-... AGENT_EVAL_MODEL=deepseek-reasoner ./scripts/agent-eval.sh
#   AGENT_EVAL_MODEL=deepseek-chat,deepseek-reasoner  (several: speed side by side)
#
# Each case is sent the way the app sends it (streaming to DeepSeek), and the
# printout gives the wait: for a tool call the whole round, for a spoken reply the first word.
#
# The test runs only when this script starts it (AGENT_EVAL=1 below): a normal ./gradlew test
# run skips it even with the key exported. AGENT_EVAL_MODEL defaults to the model new installs get.
# The offline half (set validity, schema and catalog coverage) runs in the normal suite as
# AgentEvalOfflineTest and needs no key.
set -euo pipefail

if [ -z "${DEEPSEEK_API_KEY:-}" ]; then
  echo "DEEPSEEK_API_KEY is not set: nothing to run (the eval talks to a real model)." >&2
  exit 1
fi

cd "$(dirname "$0")/.."
export JAVA_HOME="${JAVA_HOME:-/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home}"

# --rerun: results are model-dependent, so a cached "up-to-date" run would be a lie.
AGENT_EVAL=1 ./gradlew :app:testDebugUnitTest --tests '*AgentEvalLiveTest*' --rerun -i \
  | grep -E '^\s*(agent eval:|ok |FAIL )' || true
