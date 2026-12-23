; Instalador único oficial de Nexus IA para Windows 11 (Inno Setup 6)
; No requiere privilegios de administrador (instala por usuario en %LOCALAPPDATA%\Programs\NexusIA)
; Cierra automáticamente procesos previos de Nexus IA antes de actualizar para evitar avisos de bloqueo.

#define MyAppName "Nexus IA para Windows"
#define MyAppVersion "1.6.1"
#define MyAppPublisher "Nexus IA"
#define MyAppExeName "NexusIA-Windows.exe"

[Setup]
AppId={{8F5E72A1-4E9D-4C2B-9A3E-71D5C902F11A}
AppName={#MyAppName}
AppVersion={#MyAppVersion}
AppPublisher={#MyAppPublisher}
DefaultDirName={localappdata}\Programs\NexusIA
DefaultGroupName=Nexus IA
PrivilegesRequired=lowest
SetupIconFile=nexus_ia.ico
OutputDir=..\releases
OutputBaseFilename=NexusIA-Setup-v1.6.1-Windows
Compression=lzma2
SolidCompression=yes
WizardStyle=modern
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
CloseApplications=yes

[Languages]
Name: "spanish"; MessagesFile: "compiler:Languages\Spanish.isl"

[Tasks]
Name: "desktopicon"; Description: "Crear acceso directo en el Escritorio"; GroupDescription: "Accesos directos:"
Name: "autostart"; Description: "Iniciar Nexus IA automáticamente en la bandeja de Windows"; GroupDescription: "Inicio automático:"

[Files]
Source: "..\build_win\dist\NexusIA-Windows\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs

[Icons]
Name: "{group}\{#MyAppName}"; Filename: "{app}\{#MyAppExeName}"
Name: "{autodesktop}\{#MyAppName}"; Filename: "{app}\{#MyAppExeName}"; Tasks: desktopicon

[Run]
Filename: "schtasks.exe"; Parameters: "/Create /TN ""NexusIABridge"" /TR ""\""{app}\{#MyAppExeName}\"" --tray"" /SC ONLOGON /RL LIMITED /F"; Flags: runhidden; Tasks: autostart
Filename: "{app}\{#MyAppExeName}"; Description: "Abrir {#MyAppName} ahora"; Flags: nowait postinstall skipifsilent

[Code]
function PrepareToInstall(var NeedsRestart: Boolean): String;
var
  ResultCode: Integer;
begin
  Exec('taskkill.exe', '/F /IM NexusIA-Windows.exe /T', '', SW_HIDE, ewWaitUntilTerminated, ResultCode);
  Exec('taskkill.exe', '/F /IM tsnet-windows.exe /T', '', SW_HIDE, ewWaitUntilTerminated, ResultCode);
  Sleep(500);
  Result := '';
end;
