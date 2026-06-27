; EyeDispLink Windows Installer
; Built with Inno Setup 6.3+
; Usage: ISCC EyeDispLink.iss /DMyAppVersion=1.0.0 /DPublishDir=..\windows-app\publish

#ifndef MyAppVersion
  #define MyAppVersion "1.0.0"
#endif

#ifndef PublishDir
  #define PublishDir "..\windows-app\publish"
#endif

#define MyAppName      "EyeDispLink"
#define MyAppPublisher "EyeDispLink"
#define MyAppURL       "https://github.com/yourorg/EyeDispLink"
#define MyAppExeName   "EyeDispLink.exe"
#define MyAppGUID      "{{A3B2C1D0-E4F5-6789-ABCD-EF0123456789}"

[Setup]
AppId={#MyAppGUID}
AppName={#MyAppName}
AppVersion={#MyAppVersion}
AppVerName={#MyAppName} {#MyAppVersion}
AppPublisher={#MyAppPublisher}
AppPublisherURL={#MyAppURL}
AppSupportURL={#MyAppURL}/issues
AppUpdatesURL={#MyAppURL}/releases
DefaultDirName={autopf}\{#MyAppName}
DefaultGroupName={#MyAppName}
AllowNoIcons=yes
LicenseFile=..\LICENSE
OutputDir=Output
OutputBaseFilename=EyeDispLink_Setup_{#MyAppVersion}
SetupIconFile=..\windows-app\EyeLink.Desktop\Assets\app.ico
Compression=lzma2/ultra64
SolidCompression=yes
WizardStyle=modern
PrivilegesRequired=lowest          ; Per-user install — no UAC needed
PrivilegesRequiredOverridesAllowed=commandline dialog
UninstallDisplayIcon={app}\{#MyAppExeName}
CloseApplications=yes
RestartApplications=no
ArchitecturesInstallIn64BitMode=x64compatible
VersionInfoVersion={#MyAppVersion}
VersionInfoCompany={#MyAppPublisher}
VersionInfoDescription={#MyAppName} — Android screen mirroring for Windows
VersionInfoProductName={#MyAppName}
VersionInfoProductVersion={#MyAppVersion}

; Auto-update manifest URL (used by the app to check for updates)
; Set via registry key below
AppComments=Screen mirroring and remote control for Android

[Languages]
Name: "english";   MessagesFile: "compiler:Default.isl"

[Tasks]
Name: "desktopicon";   Description: "{cm:CreateDesktopIcon}";  GroupDescription: "{cm:AdditionalIcons}"; Flags: unchecked
Name: "startuprun";    Description: "Start EyeDispLink with Windows"; GroupDescription: "Options:"; Flags: unchecked

[Files]
; Main executable (self-contained single-file publish)
Source: "{#PublishDir}\{#MyAppExeName}"; DestDir: "{app}"; Flags: ignoreversion

; Visual C++ runtime (FFmpeg dependency — shipped alongside)
; Source: "{#PublishDir}\*.dll"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs

[Icons]
Name: "{group}\{#MyAppName}";          Filename: "{app}\{#MyAppExeName}"
Name: "{group}\Uninstall {#MyAppName}"; Filename: "{uninstallexe}"
Name: "{autodesktop}\{#MyAppName}";    Filename: "{app}\{#MyAppExeName}"; Tasks: desktopicon

[Registry]
; Store install path for auto-updater
Root: HKCU; Subkey: "Software\{#MyAppName}"; ValueType: string; \
  ValueName: "InstallPath";  ValueData: "{app}"; Flags: uninsdeletevalue
Root: HKCU; Subkey: "Software\{#MyAppName}"; ValueType: string; \
  ValueName: "Version";      ValueData: "{#MyAppVersion}"; Flags: uninsdeletevalue
Root: HKCU; Subkey: "Software\{#MyAppName}"; ValueType: string; \
  ValueName: "UpdatesURL";   ValueData: "{#MyAppURL}/releases/latest/download"; Flags: uninsdeletevalue

; Windows startup (optional — only when task checked)
Root: HKCU; Subkey: "Software\Microsoft\Windows\CurrentVersion\Run"; \
  ValueType: string; ValueName: "{#MyAppName}"; ValueData: """{app}\{#MyAppExeName}"""; \
  Tasks: startuprun; Flags: uninsdeletevalue

[Run]
; Launch after install
Filename: "{app}\{#MyAppExeName}"; \
  Description: "{cm:LaunchProgram,{#MyAppName}}"; \
  Flags: nowait postinstall skipifsilent

[UninstallRun]
; Kill the process before uninstall
Filename: "taskkill"; Parameters: "/f /im {#MyAppExeName}"; Flags: runhidden; RunOnceId: "KillApp"

[Code]
// ── Auto-update check at startup of installer ────────────────────────────────
// (Optional: check if a newer installer is available before running this one)
procedure InitializeWizard;
begin
  // Nothing required for basic installer
end;

// Warn if older version is already installed (InnoSetup handles this natively via AppId)
function InitializeSetup: Boolean;
begin
  Result := True;
end;
