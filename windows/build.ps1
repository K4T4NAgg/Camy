$ErrorActionPreference = "Stop"
$PSNativeCommandUseErrorActionPreference = $true
$ProgressPreference = "SilentlyContinue"

python -m pip install -r requirements.txt pyinstaller

# ADB oficial de Google
Invoke-WebRequest https://dl.google.com/android/repository/platform-tools-latest-windows.zip -OutFile pt.zip
Expand-Archive pt.zip -DestinationPath . -Force

# Camara virtual Unity Capture (MIT), fijada a una version y verificada
$base = "https://raw.githubusercontent.com/schellingb/UnityCapture/3ed54c325e0ad71afcf4f246c07e5e17b3d7f2d2"
$dlls = @{
    "UnityCaptureFilter32.dll" = "aa3ebdf03dea7f3aab3dd7b724751f49ed71672256b57c6a19aa6809cabf30ba"
    "UnityCaptureFilter64.dll" = "72812f5363d8ecb45632253f8c8c888844b1b62e27616f3c8cc21064ccde25e5"
}
New-Item -ItemType Directory -Force driver | Out-Null
foreach ($name in $dlls.Keys) {
    Invoke-WebRequest "$base/Install/$name" -OutFile "driver/$name"
    if ((Get-FileHash "driver/$name").Hash -ne $dlls[$name]) { throw "Archivo alterado: $name" }
}
Invoke-WebRequest "$base/README.md" -OutFile driver/UnityCapture-LICENCIA.md

python -m PyInstaller --noconfirm --clean --onedir --windowed --name WebcamPro `
    --collect-all customtkinter --collect-all av --collect-all pyvirtualcam `
    --add-binary "platform-tools/adb.exe;adb" `
    --add-binary "platform-tools/AdbWinApi.dll;adb" `
    --add-binary "platform-tools/AdbWinUsbApi.dll;adb" `
    main.py

choco install innosetup -y --no-progress
$iscc = Get-ChildItem "${env:ProgramFiles(x86)}\Inno Setup*\ISCC.exe", "$env:ProgramFiles\Inno Setup*\ISCC.exe" -ErrorAction SilentlyContinue |
    Select-Object -First 1
if (-not $iscc) { throw "No se encontro Inno Setup" }
& $iscc.FullName installer.iss
