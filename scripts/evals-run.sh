#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright (C) 2026 Kex Agent AI Contributors
set -euo pipefail

if [[ $# -lt 1 || $# -gt 3 ]]; then
  echo 'Usage: scripts/evals-run.sh MODEL [REPORT_PATH [BASELINE_REPORT_PATH]]' >&2
  exit 2
fi

provider="${KEX_AGENT_LLM_PROVIDER:-anthropic}"
suite="${KEX_EVAL_SUITE:-agent}"

case "$provider" in
  anthropic)
    : "${ANTHROPIC_API_KEY:?Set ANTHROPIC_API_KEY for a real provider evaluation}"
    ;;
  openai)
    if [[ -z "${KEX_EVAL_API_KEY:-}" ]]; then
      : "${OPENROUTER_API_KEY:?Set OPENROUTER_API_KEY or KEX_EVAL_API_KEY for an openai evaluation}"
    fi
    ;;
  local)
    : "${KEX_EVAL_BASE_URL:?Set KEX_EVAL_BASE_URL for a local OpenAI-compatible evaluation}"
    ;;
  *)
    echo 'Provider must be anthropic, openai or local' >&2
    exit 2
    ;;
esac

case "$suite" in
  agent) test_class="AgentReliabilityEvalTest"; default_report="target/agent-evals/candidate.json" ;;
  reasoner) test_class="ReasonerEvalTest"; default_report="target/agent-evals/reasoner-candidate.json" ;;
  conversation) test_class="ConversationEvalTest"; default_report="target/agent-evals/conversation-candidate.json" ;;
  bench) test_class="BaselineInvestigationEvalTest"; default_report="target/agent-evals/bench-baseline.json" ;;
  bench-single) test_class="SingleAgentInvestigationEvalTest"; default_report="target/agent-evals/bench-single-agent.json" ;;
  topology) test_class="TopologyChoiceEvalTest"; default_report="target/agent-evals/topology-candidate.json" ;;
  *) echo 'KEX_EVAL_SUITE must be agent, reasoner, conversation, bench, bench-single or topology' >&2; exit 2 ;;
esac

export KEX_RUN_AGENT_EVALS=true
export KEX_EVAL_MODEL="$1"
export KEX_EVAL_REPORT="${2:-$default_report}"
export KEX_EVAL_BASELINE="${3:-}"
export KEX_EVAL_REPETITIONS="${KEX_EVAL_REPETITIONS:-3}"
if ! [[ "$KEX_EVAL_REPETITIONS" =~ ^([2-9]|10)$ ]]; then
  echo 'KEX_EVAL_REPETITIONS must be 2 through 10' >&2
  exit 2
fi
export KEX_EVAL_REVISION="${KEX_EVAL_REVISION:-$(git rev-parse HEAD)}"

evaluation_marker="$(mktemp)"
trap 'rm -f -- "$evaluation_marker"' EXIT
./mvnw -B --no-transfer-progress test "-Dtest=${test_class}" -DexcludedGroups=
[[ -s "$KEX_EVAL_REPORT" && "$KEX_EVAL_REPORT" -nt "$evaluation_marker" ]] \
  || { echo 'Evaluation produced no fresh report (check eval tag selection)' >&2; exit 1; }
