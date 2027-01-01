param(
    [string]$BuildDirectory,
    [string]$BuildPython,
    [switch]$WithoutWebView2
)

$ErrorActionPreference = 'Stop'
$version = '1.4.2'
$project = Split-Path -Parent $PSScriptRoot
$cache = Join-Path $PSScriptRoot '.packages'
$pythonArchive = 'python-3.14.11-embed-amd64.zip'

function Get-VerifiedPackage($Name, $Uri, $Sha256) {
    $file = Join-Path $cache $Name
    if (-not (Test-Path -LiteralPath $file)) {
        & curl.exe --fail --location --silent --show-error --retry 2 --output $file $Uri
        if ($LASTEXITCODE -ne 0) { throw "Could not download $Name." }
    }
    if ((Get-FileHash -LiteralPath $file -Algorithm SHA256).Hash -ne $Sha256) {
        throw "Unexpected SHA-256 for $file. Check the file before retrying."
    }
    return $file
}

New-Item -ItemType Directory -Path $cache -Force | Out-Null
if (-not $BuildDirectory) { $BuildDirectory = Join-Path $cache ('release-' + [Guid]::NewGuid().ToString('N')) }
if (-not $BuildPython) { $BuildPython = Join-Path $project '.venv/Scripts/python.exe' }
$release = [IO.Path]::GetFullPath($BuildDirectory)
if (Test-Path -LiteralPath $release) { throw "Choose a new build directory. $release already exists." }

$pythonZip = Get-VerifiedPackage $pythonArchive "https://www.python.org/ftp/python/3.14.11/$pythonArchive" `
    '52B9775FE08EB7344068FB2EA161482CD78FDCCBBE921603271CD60AAAEC5964'
$app = Join-Path $release 'Media Collector'
$python = Join-Path $app 'runtime/python'
$dependencies = Join-Path $release 'packages'
New-Item -ItemType Directory -Path $python -Force | Out-Null
Expand-Archive -LiteralPath $pythonZip -DestinationPath $python
@('python314.zip', '.', 'packages', '..\..') | Set-Content -LiteralPath (Join-Path $python 'python314._pth') -Encoding ASCII

& $BuildPython -m pip --disable-pip-version-check install --target $dependencies --platform win_amd64 `
    --implementation cp --python-version 3.14 --only-binary=:all: --ignore-installed --no-compile `
    -r (Join-Path $PSScriptRoot 'portable-requirements.txt')
if ($LASTEXITCODE -ne 0) { throw 'Could not install portable Python packages.' }
$installedPackages = Join-Path $python 'packages'
New-Item -ItemType Directory -Path $installedPackages | Out-Null
Get-ChildItem -LiteralPath $dependencies | Where-Object Name -ne 'bin' | ForEach-Object {
    Move-Item -LiteralPath $_.FullName -Destination $installedPackages
}

if (-not $WithoutWebView2) {
    $webViewVersion = '158.0.4370.61'
    $webViewArchive = "Microsoft.WebView2.FixedVersionRuntime.$webViewVersion.x64.cab"
    $webViewCab = Get-VerifiedPackage $webViewArchive "https://msedge.sf.dl.delivery.mp.microsoft.com/filestreamingservice/files/fb04cb1e-4719-4b6d-adbd-c0733f160944/$webViewArchive" `
        '46F5D06FA2D0709513F0E92DF5ECE1D95ACD22B2748BB17385BD35E8B0514567'
    $webViewFiles = Join-Path $release 'webview-cab'
    New-Item -ItemType Directory -Path $webViewFiles | Out-Null
    & expand.exe -F:* $webViewCab $webViewFiles | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Could not extract the fixed WebView2 runtime.' }
    $fixedRuntime = Join-Path $webViewFiles ([IO.Path]::GetFileNameWithoutExtension($webViewArchive))
    if (-not (Test-Path -LiteralPath (Join-Path $fixedRuntime 'msedgewebview2.exe'))) { throw 'Missing WebView2 executable.' }
    Move-Item -LiteralPath $fixedRuntime -Destination (Join-Path $app 'runtime/webview2')
}

foreach ($directory in @('collector', 'web', 'bin')) {
    $destination = Join-Path $app $directory
    New-Item -ItemType Directory -Path $destination | Out-Null
    $files = Get-ChildItem -LiteralPath (Join-Path $project $directory) -File
    if ($directory -eq 'bin') { $files = $files | Where-Object Name -in 'ffmpeg.exe','ffprobe.exe','FFmpeg-LICENSE.txt' }
    foreach ($file in $files) { Copy-Item -LiteralPath $file.FullName -Destination $destination }
}
Copy-Item -LiteralPath (Join-Path $project 'web/bili') -Destination (Join-Path $app 'web/bili') -Recurse
foreach ($file in @('ffmpeg.exe', 'ffprobe.exe', 'FFmpeg-LICENSE.txt')) {
    if (-not (Test-Path -LiteralPath (Join-Path $app "bin/$file"))) { throw "Missing $file from project bin directory." }
}
Copy-Item -LiteralPath (Join-Path $project 'Media Collector.exe.config') -Destination $app
$readme = if ($WithoutWebView2) { 'portable-readme-lite.txt' } else { 'portable-readme.txt' }
Get-Content -LiteralPath (Join-Path $PSScriptRoot $readme) -Encoding UTF8 |
    Set-Content -LiteralPath (Join-Path $app 'Read me.txt') -Encoding UTF8
& (Join-Path $PSScriptRoot 'build.ps1') -OutputPath (Join-Path $app 'Media Collector.exe') | Out-Null

$edition = if ($WithoutWebView2) { '便携版（不带 WebView2）' } else { '完整版' }
$zip = Join-Path $release "Media Collector $version - Windows $edition x64.zip"
& tar.exe -a -cf $zip -C $release 'Media Collector'
if ($LASTEXITCODE -ne 0) { throw 'Could not create the portable edition ZIP.' }
Get-Item -LiteralPath $zip
