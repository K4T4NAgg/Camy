[Setup]
AppId={{7C1E5B2A-9D4F-4E8B-A6C3-2F5D8B1E9A47}
AppName=WebcamPro
AppVersion=2.0
AppPublisher=WebcamPro
DefaultDirName={autopf}\WebcamPro
DefaultGroupName=WebcamPro
DisableProgramGroupPage=yes
PrivilegesRequired=admin
MinVersion=10.0
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
OutputDir=dist-installer
OutputBaseFilename=WebcamPro-Setup
UninstallDisplayIcon={app}\WebcamPro.exe
Compression=lzma2
SolidCompression=yes
WizardStyle=modern

[Languages]
Name: "es"; MessagesFile: "compiler:Languages\Spanish.isl"

[Tasks]
Name: "desktopicon"; Description: "{cm:CreateDesktopIcon}"

[Files]
Source: "dist\WebcamPro\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs
Source: "driver\*"; DestDir: "{app}\driver"; Flags: ignoreversion restartreplace uninsrestartdelete

[Icons]
Name: "{group}\WebcamPro"; Filename: "{app}\WebcamPro.exe"
Name: "{autodesktop}\WebcamPro"; Filename: "{app}\WebcamPro.exe"; Tasks: desktopicon

[Run]
Filename: "{sys}\regsvr32.exe"; Parameters: "/s ""{app}\driver\UnityCaptureFilter64.dll"" /i:UnityCaptureName=WebcamPro"; Flags: runhidden
Filename: "{syswow64}\regsvr32.exe"; Parameters: "/s ""{app}\driver\UnityCaptureFilter32.dll"" /i:UnityCaptureName=WebcamPro"; Flags: runhidden
Filename: "{app}\WebcamPro.exe"; Description: "Abrir WebcamPro"; Flags: postinstall nowait skipifsilent runasoriginaluser

[UninstallRun]
Filename: "{sys}\regsvr32.exe"; Parameters: "/s /u ""{app}\driver\UnityCaptureFilter64.dll"""; Flags: runhidden; RunOnceId: "cam64"
Filename: "{syswow64}\regsvr32.exe"; Parameters: "/s /u ""{app}\driver\UnityCaptureFilter32.dll"""; Flags: runhidden; RunOnceId: "cam32"
