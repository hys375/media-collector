param(
    [string]$Iscc,
    [string]$BuildDirectory
)

$ErrorActionPreference = 'Stop'
$project = Split-Path -Parent $PSScriptRoot
$cache = Join-Path $PSScriptRoot '.packages'
$bootstrapper = Join-Path $cache 'MicrosoftEdgeWebView2Setup.exe'

New-Item -ItemType Directory -Path $cache -Force | Out-Null
if (-not (Test-Path -LiteralPath $bootstrapper)) {
    $uri = 'https://go.microsoft.com/fwlink/p/?LinkId=2124703'
    & curl.exe --fail --location --silent --show-error --retry 2 --output $bootstrapper $uri
    if ($LASTEXITCODE -ne 0) { throw 'Could not download the Microsoft Edge WebView2 bootstrapper.' }
}
$signature = Get-AuthenticodeSignature -LiteralPath $bootstrapper
if ($signature.Status -ne 'Valid' -or -not $signature.SignerCertificate -or
    $signature.SignerCertificate.Subject -notmatch '(^|, )CN=Microsoft Corporation(,|$)') {
    throw 'The WebView2 bootstrapper does not have a valid Microsoft signature.'
}

if (-not $Iscc) {
    $command = Get-Command ISCC.exe -ErrorAction SilentlyContinue
    if ($command) { $Iscc = $command.Source }
}
if (-not $Iscc -or -not (Test-Path -LiteralPath $Iscc)) {
    throw 'Specify the Inno Setup 6 compiler with -Iscc <path to ISCC.exe>.'
}

$scriptPath = Join-Path $PSScriptRoot 'installer.iss'
if ($BuildDirectory) {
    $source = Join-Path ([IO.Path]::GetFullPath($BuildDirectory)) 'Media Collector'
    if (-not (Test-Path -LiteralPath $source)) { throw "Full edition build not found: $source" }
    & $Iscc "/DAppSource=$source" $scriptPath
} else {
    & $Iscc $scriptPath
}
if ($LASTEXITCODE -ne 0) { throw 'Inno Setup compilation failed.' }
Get-ChildItem -LiteralPath (Join-Path $project 'dist') -Filter 'Media Collector * - Windows Setup.exe' |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1
