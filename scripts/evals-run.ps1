# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright (C) 2026 Kex Agent AI Contributors
param(
    [Parameter(Mandatory = $true)]
    [string]$Model,

    [string]$ReportPath = '',

    [string]$BaselinePath = '',

    [ValidateSet('anthropic', 'openai', 'local')]
    [string]$Provider = $(if ($env:KEX_AGENT_LLM_PROVIDER) { $env:KEX_AGENT_LLM_PROVIDER } else { 'anthropic' }),

    [ValidateSet('agent', 'reasoner', 'bench', 'bench-single', 'topology')]
    [string]$Suite = $(if ($env:KEX_EVAL_SUITE) { $env:KEX_EVAL_SUITE } else { 'agent' }),

    [string]$BaseUrl = $env:KEX_EVAL_BASE_URL,

    [string]$ApiKey = $env:KEX_EVAL_API_KEY,

    [string]$Timeout = $env:KEX_EVAL_TIMEOUT,

    [string]$ExtraBody = $env:KEX_EVAL_EXTRA_BODY,

    [ValidateRange(2, 10)]
    [int]$Repetitions = $(if ($env:KEX_EVAL_REPETITIONS) { [int]$env:KEX_EVAL_REPETITIONS } else { 3 })
)

$ErrorActionPreference = 'Stop'

if ($Provider -eq 'anthropic' -and [string]::IsNullOrWhiteSpace($env:ANTHROPIC_API_KEY)) {
    throw 'Set ANTHROPIC_API_KEY for an anthropic evaluation.'
}
if ($Provider -eq 'openai' -and [string]::IsNullOrWhiteSpace($ApiKey) -and [string]::IsNullOrWhiteSpace($env:OPENROUTER_API_KEY)) {
    throw 'Set OPENROUTER_API_KEY or -ApiKey for an openai evaluation.'
}
if ($Provider -eq 'local' -and [string]::IsNullOrWhiteSpace($BaseUrl)) {
    throw 'Set -BaseUrl (or KEX_EVAL_BASE_URL) for a local OpenAI-compatible evaluation.'
}

$testClass = switch ($Suite) { 'reasoner' { 'ReasonerEvalTest' } 'bench' { 'BaselineInvestigationEvalTest' } 'bench-single' { 'SingleAgentInvestigationEvalTest' } 'topology' { 'TopologyChoiceEvalTest' } default { 'AgentReliabilityEvalTest' } }
if ([string]::IsNullOrWhiteSpace($ReportPath)) {
    $ReportPath = switch ($Suite) { 'reasoner' { 'target/agent-evals/reasoner-candidate.json' } 'bench' { 'target/agent-evals/bench-baseline.json' } 'bench-single' { 'target/agent-evals/bench-single-agent.json' } 'topology' { 'target/agent-evals/topology-candidate.json' } default { 'target/agent-evals/candidate.json' } }
}

$env:KEX_RUN_AGENT_EVALS = 'true'
$env:KEX_AGENT_LLM_PROVIDER = $Provider
$env:KEX_EVAL_SUITE = $Suite
$env:KEX_EVAL_MODEL = $Model
$env:KEX_EVAL_REPORT = $ReportPath
$env:KEX_EVAL_BASELINE = $BaselinePath
$env:KEX_EVAL_REPETITIONS = "$Repetitions"
$env:KEX_EVAL_REVISION = if ($env:KEX_EVAL_REVISION) { $env:KEX_EVAL_REVISION } else { (git rev-parse HEAD).Trim() }
if (-not [string]::IsNullOrWhiteSpace($BaseUrl)) { $env:KEX_EVAL_BASE_URL = $BaseUrl }
if (-not [string]::IsNullOrWhiteSpace($ApiKey)) { $env:KEX_EVAL_API_KEY = $ApiKey }
if (-not [string]::IsNullOrWhiteSpace($Timeout)) { $env:KEX_EVAL_TIMEOUT = $Timeout }
if (-not [string]::IsNullOrWhiteSpace($ExtraBody)) { $env:KEX_EVAL_EXTRA_BODY = $ExtraBody }

$startedAt = Get-Date
& ./mvnw -B --no-transfer-progress test "-Dtest=$testClass" '-DexcludedGroups='
if ($LASTEXITCODE -ne 0) {
    exit $LASTEXITCODE
}
if (-not (Test-Path $ReportPath) -or (Get-Item $ReportPath).Length -eq 0 -or (Get-Item $ReportPath).LastWriteTime -lt $startedAt) {
    throw "Evaluation produced no fresh report at $ReportPath"
}
Write-Output "Report ready: $ReportPath"
