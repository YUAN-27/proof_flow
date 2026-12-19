#Requires -Version 7.4
[CmdletBinding()]
param(
    [string]$ApiRoot = "$PSScriptRoot/..",
    [string]$WebRoot = "$PSScriptRoot/..",
    [string]$OcrRoot = "$PSScriptRoot/..",
    [string]$AgentRoot = "$PSScriptRoot/.."
)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
if (-not $IsWindows) { throw 'Local OCR requires Windows.' }
if (-not (Test-Path "$ApiRoot/infra/mysql/migrations/V010__investigation_progress.sql")) {
    throw 'Select the integrated checkouts first (see docs/local-stack.md).'
}
$dir = [IO.Path]::GetFullPath("$PSScriptRoot/../data/local")
$null = New-Item -ItemType Directory -Force -Path "$dir/bin"
$mysql = "$dir/mysql-8.4.8-winx64/bin/mysqld.exe"
if (-not (Test-Path -LiteralPath $mysql)) {
    $zip = "$dir/mysql-8.4.8.zip"
    curl.exe -fLsS --retry 3 -C - -o $zip https://cdn.mysql.com/archives/mysql-8.4/mysql-8.4.8-winx64.zip
    $expected = '53685BB61A1EFC5ECC1B35C1B6BD0D30BA799F4943A1EF2C34DF464F5A774C7F'
    if ((Get-FileHash $zip -Algorithm SHA256).Hash -ne $expected) { throw 'Invalid MySQL archive' }
    tar.exe -xf $zip -C $dir mysql-8.4.8-winx64/bin mysql-8.4.8-winx64/share mysql-8.4.8-winx64/lib/plugin
}
$signature = Get-AuthenticodeSignature $mysql
if ($signature.Status -ne 'Valid' -or $signature.SignerCertificate.Subject -notlike '*Oracle America*') {
    throw 'Unverified MySQL distribution'
}

if (-not (Test-Path "$dir/bin/minio.exe")) {
    $previous = $env:GOBIN, $env:CGO_ENABLED
    try {
        $env:GOBIN = "$dir/bin"
        $env:CGO_ENABLED = '0'
        go install github.com/minio/minio@RELEASE.2025-10-15T17-29-55Z
    } finally { $env:GOBIN, $env:CGO_ENABLED = $previous }
}
if (-not (go version -m "$dir/bin/minio.exe" | Select-String 'github.com/minio/minio\s+v0.0.0-20251015172955-9e49d5e7a648')) {
    throw 'Unexpected MinIO release'
}

mvn.cmd -ntp -f "$ApiRoot/apps/business-api/pom.xml" -DskipTests package
if (-not (Test-Path "$WebRoot/apps/frontend/node_modules")) {
    npm.cmd --prefix "$WebRoot/apps/frontend" ci
}
npm.cmd --prefix "$WebRoot/apps/frontend" run build
foreach ($root in (@($OcrRoot, $AgentRoot) | Select-Object -Unique)) {
    uv sync --locked --directory "$root/apps/agent-service"
}
