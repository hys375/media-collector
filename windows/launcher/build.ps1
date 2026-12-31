param([string]$OutputPath)

$ErrorActionPreference = 'Stop'
$project = Split-Path -Parent $PSScriptRoot
$packages = Join-Path $PSScriptRoot '.packages'
$sdk = Join-Path $packages 'WebView2'
$version = '1.0.4370.26'
if (-not (Test-Path -LiteralPath (Join-Path $sdk 'lib/net462/Microsoft.Web.WebView2.Core.dll'))) {
    New-Item -ItemType Directory -Path $packages -Force | Out-Null
    $archive = Join-Path $packages 'WebView2.zip'
    $uri = "https://api.nuget.org/v3-flatcontainer/microsoft.web.webview2/$version/microsoft.web.webview2.$version.nupkg"
    Invoke-WebRequest -Uri $uri -OutFile $archive
    Expand-Archive -LiteralPath $archive -DestinationPath $sdk -Force
}

if (-not $OutputPath) { $OutputPath = Join-Path $project 'Media Collector.exe' }
$target = [System.IO.Path]::GetFullPath($OutputPath)
$runtime = Join-Path (Split-Path -Parent $target) 'launcher/runtime'
New-Item -ItemType Directory -Path $runtime -Force | Out-Null
$libraries = 'Microsoft.Web.WebView2.Core.dll', 'Microsoft.Web.WebView2.WinForms.dll'
foreach ($library in $libraries) {
    Copy-Item -LiteralPath (Join-Path $sdk "lib/net462/$library") -Destination $runtime
}
Copy-Item -LiteralPath (Join-Path $sdk 'runtimes/win-x64/native/WebView2Loader.dll') -Destination $runtime
Copy-Item -LiteralPath (Join-Path $sdk 'LICENSE.txt'),(Join-Path $sdk 'NOTICE.txt') -Destination $runtime

$compiler = Join-Path $env:WINDIR 'Microsoft.NET/Framework64/v4.0.30319/csc.exe'
$temporary = Join-Path $packages ('MediaCollector.' + [Guid]::NewGuid().ToString('N') + '.exe')
$icon = Join-Path $PSScriptRoot 'app-icon.ico'
$manifest = Join-Path $PSScriptRoot 'desktop.manifest'
$sources = 'WindowsLauncher.cs', 'DesktopService.cs', 'WindowAppearance.cs', 'LoadingPanel.cs', 'TrayMenu.cs', 'AssemblyInfo.cs' | ForEach-Object { Join-Path $PSScriptRoot $_ }
$references = @('/reference:System.Windows.Forms.dll', '/reference:System.Drawing.dll',
    '/reference:System.Net.Http.dll', '/reference:System.Web.Extensions.dll')
$references += $libraries | ForEach-Object { '/reference:' + (Join-Path $runtime $_) }
& $compiler /nologo /target:winexe /platform:x64 /codepage:65001 "/win32manifest:$manifest" "/win32icon:$icon" "/resource:$icon,MediaCollector.Icon" "/out:$temporary" @references @sources
if ($LASTEXITCODE -ne 0) { throw 'Windows launcher compilation failed.' }
Move-Item -LiteralPath $temporary -Destination $target -Force
Get-Item -LiteralPath $target
