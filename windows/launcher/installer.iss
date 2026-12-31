; Build the full edition package and ZIP first, then build this installer:
;   .\launcher\portable.ps1 -BuildDirectory .\dist\build-1.3.6-full
;   .\launcher\setup.ps1 -Iscc <path to Inno Setup 6 ISCC.exe>
;
; The installer does not include runtime\webview2. It uses the system
; Evergreen WebView2 Runtime and installs it with the bundled Microsoft
; bootstrapper when no runtime is detected.

#define AppName "Media Collector"
#define AppVersion "1.3.6"
#define AppExe "Media Collector.exe"
#ifndef AppSource
#define AppSource "..\dist\build-1.3.6-full\Media Collector"
#endif
#define WebView2Bootstrapper ".packages\MicrosoftEdgeWebView2Setup.exe"

[Setup]
AppId={{6D1F8D0E-6B8A-4C1F-9E5B-3A2C7D9F4E11}
AppName={#AppName}
AppVersion={#AppVersion}
AppVerName={#AppName} {#AppVersion}
AppPublisher=Media Collector
AppPublisherURL=https://github.com/hys375/media-collector
AppSupportURL=https://github.com/hys375/media-collector/issues
AppUpdatesURL=https://github.com/hys375/media-collector/releases
DefaultDirName={localappdata}\Programs\{#AppName}
DefaultGroupName={#AppName}
DisableProgramGroupPage=yes
PrivilegesRequired=lowest
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
OutputDir=..\dist
OutputBaseFilename=Media Collector {#AppVersion} - Windows Setup
SetupIconFile=app-icon.ico
UninstallDisplayIcon={app}\{#AppExe}
UninstallDisplayName={#AppName} {#AppVersion}
VersionInfoVersion={#AppVersion}.0
VersionInfoProductVersion={#AppVersion}
VersionInfoProductName={#AppName}
VersionInfoCompany=Media Collector
VersionInfoDescription={#AppName} {#AppVersion} 安装程序
LicenseFile=..\..\LICENSE
Compression=lzma2/max
SolidCompression=yes
WizardStyle=modern
ShowLanguageDialog=no
CloseApplications=yes
RestartApplications=no
AllowNoIcons=yes
MinVersion=10.0

[Languages]
Name: "chinesesimplified"; MessagesFile: "ChineseSimplified.isl"

[Tasks]
Name: "desktopicon"; Description: "创建桌面快捷方式"; GroupDescription: "附加任务："; Flags: unchecked

[InstallDelete]
; 旧版安装包曾内置固定版 WebView2；升级时移除，改用系统运行时。
Type: filesandordirs; Name: "{app}\runtime\webview2"

[Files]
Source: "{#AppSource}\*"; DestDir: "{app}"; Excludes: "runtime\webview2\*"; Flags: ignoreversion recursesubdirs createallsubdirs
Source: "{#WebView2Bootstrapper}"; Flags: dontcopy

[Icons]
Name: "{group}\{#AppName}"; Filename: "{app}\{#AppExe}"; WorkingDir: "{app}"
Name: "{group}\卸载 {#AppName}"; Filename: "{uninstallexe}"
Name: "{autodesktop}\{#AppName}"; Filename: "{app}\{#AppExe}"; WorkingDir: "{app}"; Tasks: desktopicon

[Run]
Filename: "{app}\{#AppExe}"; Description: "启动 {#AppName}"; Flags: nowait postinstall skipifsilent

[Code]
const
  WebView2ClientKey = 'Software\Microsoft\EdgeUpdate\Clients\{F3017226-FE2A-4295-8BDF-00C3A9A7E4C5}';

function IsWebView2VersionRegistered(RootKey: Integer; const SubKey: String): Boolean;
var
  Version: String;
begin
  Result := RegQueryStringValue(RootKey, SubKey, 'pv', Version)
    and (Trim(Version) <> '') and (Version <> '0.0.0.0');
end;

function IsWebView2RuntimeInstalled: Boolean;
begin
  Result := IsWebView2VersionRegistered(HKCU, WebView2ClientKey)
    or IsWebView2VersionRegistered(HKLM32, WebView2ClientKey)
    or IsWebView2VersionRegistered(HKLM64, WebView2ClientKey);
end;

function PrepareToInstall(var NeedsRestart: Boolean): String;
var
  ResultCode: Integer;
  Bootstrapper: String;
begin
  Result := '';
  if IsWebView2RuntimeInstalled then Exit;

  if MsgBox('未检测到 Microsoft Edge WebView2 Runtime，Media Collector 需要它来显示界面。' + #13#10#13#10 +
    '安装程序将联网下载并安装 WebView2 Runtime，可能需要几分钟。' + #13#10#13#10 +
    '是否继续安装？', mbConfirmation, MB_YESNO) <> IDYES then
  begin
    Result := '安装已取消：缺少 Microsoft Edge WebView2 Runtime。';
    Exit;
  end;

  ExtractTemporaryFile('MicrosoftEdgeWebView2Setup.exe');
  Bootstrapper := ExpandConstant('{tmp}\MicrosoftEdgeWebView2Setup.exe');
  if not Exec(Bootstrapper, '/silent /install', '', SW_SHOW, ewWaitUntilTerminated, ResultCode) then
  begin
    Result := '无法启动 WebView2 Runtime 安装程序。请检查网络连接后重试，或手动安装 Microsoft Edge WebView2 Runtime 后重新运行本安装程序。';
    Exit;
  end;
  if ResultCode <> 0 then
  begin
    Result := Format('WebView2 Runtime 安装失败（退出代码 %d）。请检查网络连接后重试，或手动安装 Microsoft Edge WebView2 Runtime 后重新运行本安装程序。', [ResultCode]);
    Exit;
  end;
  if not IsWebView2RuntimeInstalled then
  begin
    Result := 'WebView2 Runtime 安装后仍未检测到。请稍后重试，或手动安装 Microsoft Edge WebView2 Runtime 后重新运行本安装程序。';
    Exit;
  end;
end;
