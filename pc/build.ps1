# Construit HTMod pour Windows (decodeurs SARSAT / radiosondes + waterfall, liaison Bluetooth avec le poste).
#   powershell -ExecutionPolicy Bypass -File build.ps1 [-NoTest] [-Run] [-Bsht E:\firmware\bsht]
#   powershell -ExecutionPolicy Bypass -File build.ps1 -Release -Notes "Nouveautes..."   (publie la Release GitHub)
# Resultat : dist\HTMod\HTMod.exe (runtime Java inclus), dist\HTMod-windows.zip, HTMod-Setup.exe (installateur)
# et HTMod-Setup.exe.sha256 (empreinte verifiee par la mise a jour integree).
# $Bsht : dossier contenant mod\src (decodeurs partages), tools\jdk et htcommander.
# La version est celle de App.VERSION (src\com\htmod\App.java) : la changer la avant une nouvelle Release.
param([switch]$NoTest, [switch]$Run, [string]$Bsht = "E:\firmware\bsht", [switch]$Release, [string]$Notes = "")

$b   = $Bsht
$w   = $PSScriptRoot
$jh  = "$b\tools\jdk\jdk-17.0.20.1+1"
$csc = "C:\Windows\Microsoft.NET\Framework64\v4.0.30319\csc.exe"
$out = "$w\out"
$env:JAVA_HOME = $jh
$env:PATH = "$jh\bin;$env:PATH"

function Fail($msg) { Write-Host "ECHEC : $msg" -ForegroundColor Red; exit 1 }

$m = Select-String -Path "$w\src\com\htmod\App.java" -Pattern 'static final String VERSION = "([0-9.]+)"'
if (-not $m) { Fail "VERSION introuvable dans App.java" }
$Version = $m.Matches[0].Groups[1].Value
Write-Host "HTMod $Version"

foreach ($d in "classes", "test-classes", "stage") {
    Remove-Item -Recurse -Force "$out\$d" -ErrorAction SilentlyContinue
    New-Item -ItemType Directory -Force "$out\$d" | Out-Null
}

# 1. Pont Bluetooth BLE + RFCOMM (.NET Framework 4 et metadonnees WinRT, presents sur tout Windows 10/11).
$fw = "C:\Windows\Microsoft.NET\Framework64\v4.0.30319"
$wm = "C:\Windows\System32\WinMetadata"
$refs = "$wm\Windows.Devices.winmd", "$wm\Windows.Foundation.winmd", "$wm\Windows.Storage.winmd", "$wm\Windows.Security.winmd",
        "$fw\System.Runtime.dll", "$fw\System.Threading.Tasks.dll", "$fw\System.Runtime.InteropServices.WindowsRuntime.dll" |
        ForEach-Object { "/r:$_" }
& $csc /nologo /optimize+ /target:exe /platform:anycpu "/out:$out\stage\btbridge.exe" $refs "$w\bridge\BtBridge.cs"
if ($LASTEXITCODE -ne 0) { Fail "csc btbridge" }

# 1 bis. Pont WhatsApp (envoi des messages POCSAG vers un groupe) : Go + bibliotheque libre whatsmeow.
#        Go est installe dans <Bsht>\tools\go (go.dev) ; les modules sont telecharges au premier build.
$go = "$b\tools\go\bin\go.exe"
if (Test-Path $go) {
    $env:GOPATH = "$b\tools\gopath"; $env:GOCACHE = "$b\tools\gocache"; $env:CGO_ENABLED = "0"
    Push-Location "$w\bridge\wa"
    & $go build -trimpath -ldflags "-s -w" -o "$out\stage\wabridge.exe" .
    $goExit = $LASTEXITCODE
    Pop-Location
    if ($goExit -ne 0) { Fail "go wabridge" }
} else {
    Write-Host "Go absent ($go) : wabridge.exe non construit (envoi WhatsApp indisponible)" -ForegroundColor Yellow
}

# 2. Appli Java : sources Windows, decodeurs SARSAT / radiosondes compris (Sarsat, Sondes, ReedSolomon : copies du
#    dossier mod\src de bsht, desormais maintenues ici et reprises par la version Android).
$src = @((Get-ChildItem "$w\src\com\htmod\*.java").FullName)
& javac -encoding UTF-8 --release 17 -Xlint:-options -d "$out\classes" $src
if ($LASTEXITCODE -ne 0) { Fail "javac" }
# Pilote MySQL/MariaDB (version RESEAU) : copie a cote du jar, reference dans le Class-Path du manifeste.
$driver = Get-ChildItem "$w\lib\mariadb-java-client-*.jar" -ErrorAction SilentlyContinue | Select-Object -First 1
if (-not $driver) { Fail "pilote MariaDB absent dans lib\ (mariadb-java-client-*.jar)" }
Copy-Item -Force $driver.FullName "$out\stage\$($driver.Name)"
$manifest = "$out\manifest.txt"
Set-Content -Encoding ascii -Path $manifest -Value "Class-Path: $($driver.Name)"
Add-Content -Encoding ascii -Path $manifest -Value ""
& jar --create --file "$out\stage\htmod.jar" --main-class com.htmod.App --manifest $manifest -C "$out\classes" . -C "$w\res" .
if ($LASTEXITCODE -ne 0) { Fail "jar" }
# Icone (logo HT) de HTMod.exe et de l'installateur, dessinee par Logo.java ; apercu des tailles dans out\logo-apercu.png
& java -cp "$out\classes" com.htmod.Logo "$out\htmod.ico" "$out\logo-apercu.png"
if ($LASTEXITCODE -ne 0) { Fail "icone" }

# 3. Tests sans poste (SBC, protocole GAIA, chaine de decodage avec les enregistrements de HTCommander).
if (-not $NoTest) {
    & javac -encoding UTF-8 --release 17 -cp "$out\classes" -d "$out\test-classes" (Get-ChildItem "$w\test\com\htmod\*.java").FullName
    if ($LASTEXITCODE -ne 0) { Fail "javac tests" }
    & java "-Dhtmod.lang=fr" -cp "$out\classes;$out\test-classes;$w\res" com.htmod.WinTest "$b\htcommander\HTCommander-main\src\test" "$w\test\data"
    if ($LASTEXITCODE -ne 0) { Fail "tests" }
}

# 4. Paquet autonome (runtime Java reduit inclus).
Remove-Item -Recurse -Force "$w\dist" -ErrorAction SilentlyContinue
& jpackage --type app-image --name HTModRes --app-version $Version --vendor HTMod `
    --input "$out\stage" --main-jar htmod.jar --main-class com.htmod.App --icon "$out\htmod.ico" `
    --add-modules java.desktop,java.prefs,java.net.http,jdk.crypto.ec,jdk.charsets,java.naming,jdk.localedata,jdk.httpserver,java.sql,java.security.sasl,java.management `
    --java-options "-Dsun.java2d.uiScale.enabled=true" `
    --dest "$w\dist"
if ($LASTEXITCODE -ne 0) { Fail "jpackage" }
Compress-Archive -Force -Path "$w\dist\HTModRes" -DestinationPath "$w\dist\HTModRes-windows.zip"

# 5. Installateur (Inno Setup 6 : winget install JRSoftware.InnoSetup) ; propose l'icone sur le Bureau.
$iscc = "$env:LOCALAPPDATA\Programs\Inno Setup 6\ISCC.exe", "${env:ProgramFiles(x86)}\Inno Setup 6\ISCC.exe",
        "$env:ProgramFiles\Inno Setup 6\ISCC.exe" | Where-Object { Test-Path $_ } | Select-Object -First 1
if ($iscc) {
    & $iscc /Q "/DAppDir=$w\dist\HTModRes" "/DOutDir=$w" "/DAppVersion=$Version" "/DIconFile=$out\htmod.ico" "$w\installer\HTModRes.iss"
    if ($LASTEXITCODE -ne 0) { Fail "Inno Setup" }
    $sha = (Get-FileHash -Algorithm SHA256 "$w\HTModRes-Setup.exe").Hash.ToLower()
    [IO.File]::WriteAllText("$w\HTModRes-Setup.exe.sha256", "$sha  HTModRes-Setup.exe`n")
    Write-Host "OK : $w\HTModRes-Setup.exe (SHA-256 $sha)" -ForegroundColor Green
} else {
    Write-Host "Inno Setup absent : HTModRes-Setup.exe non reconstruit" -ForegroundColor Yellow
}

Write-Host "OK : $w\dist\HTModRes\HTModRes.exe" -ForegroundColor Green
if ($Run) { & "$w\dist\HTModRes\HTModRes.exe" }
