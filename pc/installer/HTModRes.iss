; Installateur HTMod RÉSEAU (Inno Setup 6), appele par build.ps1 :
;   ISCC.exe /DAppDir=<dist\HTModRes> /DOutDir=<dossier de sortie> /DAppVersion=5.1 installer\HTModRes.iss
; Resultat : HTModRes-Setup.exe (propose l'icone sur le Bureau)
; AppId distinct de HTMod normal : les deux peuvent cohabiter.

#ifndef AppVersion
  #define AppVersion "5.1"
#endif

[Setup]
AppId={{A3F1D9C4-5E82-4B17-A6D0-9C2E7F3B10A5}
AppName=HTMod RESEAU
AppVersion={#AppVersion}
AppVerName=HTMod RESEAU {#AppVersion}
AppPublisher=HTMod
DefaultDirName={autopf}\HTModRes
DefaultGroupName=HTMod RESEAU
DisableProgramGroupPage=yes
PrivilegesRequired=lowest
PrivilegesRequiredOverridesAllowed=dialog
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
OutputDir={#OutDir}
OutputBaseFilename=HTModRes-Setup
UninstallDisplayIcon={app}\HTModRes.exe
#ifdef IconFile
SetupIconFile={#IconFile}
#endif
Compression=lzma2/max
SolidCompression=yes
WizardStyle=modern
CloseApplications=yes

[Languages]
Name: "fr"; MessagesFile: "compiler:Languages\French.isl"

[Tasks]
Name: "desktopicon"; Description: "{cm:CreateDesktopIcon}"; GroupDescription: "{cm:AdditionalIcons}"

[Files]
Source: "{#AppDir}\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs

[Icons]
Name: "{group}\HTMod RESEAU"; Filename: "{app}\HTModRes.exe"
Name: "{group}\{cm:UninstallProgram,HTMod RESEAU}"; Filename: "{uninstallexe}"
Name: "{autodesktop}\HTMod RESEAU"; Filename: "{app}\HTModRes.exe"; Tasks: desktopicon

[Run]
Filename: "{app}\HTModRes.exe"; Description: "{cm:LaunchProgram,HTMod RESEAU}"; Flags: nowait postinstall skipifsilent
; mise a jour lancee par l'application (/SILENT /UPDATE=1) : relance a la fin
Filename: "{app}\HTModRes.exe"; Flags: nowait; Check: IsUpdate

[Code]
function IsUpdate: Boolean;
begin
  Result := ExpandConstant('{param:UPDATE|0}') = '1';
end;
