param(
    [string]$OcrDir = "$PSScriptRoot/../../apps/agent-service",
    [string]$AgentDir = "$PSScriptRoot/../../apps/agent-service"
)
$ErrorActionPreference = 'Stop'
$oldOcr = $env:PROOFFLOW_TEST_OCR_DIR
$oldAgent = $env:PROOFFLOW_TEST_AGENT_DIR
try {
    $env:PROOFFLOW_TEST_OCR_DIR = (Resolve-Path -LiteralPath $OcrDir).Path
    $env:PROOFFLOW_TEST_AGENT_DIR = (Resolve-Path -LiteralPath $AgentDir).Path
    if ($env:PROOF_FLOW_TEST_MYSQL_URL) { throw 'This smoke test requires the isolated H2 database.' }
    mvn -o -f "$PSScriptRoot/../../apps/business-api/pom.xml" '-Dtest=OcrPipelineTest' test
    if ($LASTEXITCODE -ne 0) { throw "OCR review test failed ($LASTEXITCODE)" }
} finally {
    $env:PROOFFLOW_TEST_OCR_DIR = $oldOcr
    $env:PROOFFLOW_TEST_AGENT_DIR = $oldAgent
}
