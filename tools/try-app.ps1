# Unpacks the zip people download, starts Upkeep.exe, and checks that it serves its page.
$ErrorActionPreference = 'Stop'
$zip = Get-ChildItem build/Upkeep-*-windows-x64.zip | Select-Object -First 1
$folder = Join-Path ([IO.Path]::GetTempPath()) "upkeep-try-$PID"
Expand-Archive $zip.FullName $folder
$app = Start-Process "$folder/Upkeep/Upkeep.exe" -ArgumentList '--no-window', '--port', '8790', '--data-dir', "$folder/data" -PassThru
try {
    $page = $null
    foreach ($try in 1..60) {
        try { $page = Invoke-WebRequest http://127.0.0.1:8790/ -UseBasicParsing; break } catch { Start-Sleep -Milliseconds 500 }
    }
    if (-not $page) { throw 'Upkeep.exe did not serve its page' }
    $token = [regex]::Match($page.Content, 'name="upkeep-token" content="([^"]+)"').Groups[1].Value
    $worlds = Invoke-WebRequest http://127.0.0.1:8790/api/worlds -Headers @{ 'X-Upkeep-Token' = $token } -UseBasicParsing
    "Works: {0:N1} MB to download, {1:N1} MB unpacked, {2:N0} MB of memory, worlds: {3}" -f ($zip.Length / 1MB),
        ((Get-ChildItem $folder/Upkeep -Recurse -File | Measure-Object Length -Sum).Sum / 1MB), ((Get-Process Upkeep | Measure-Object WorkingSet64 -Sum).Sum / 1MB), $worlds.Content
} finally {
    Stop-Process -Id $app.Id -Force
    Wait-Process -Id $app.Id -ErrorAction SilentlyContinue
    Get-Process Upkeep -ErrorAction SilentlyContinue | Where-Object { $_.Path -like "$folder*" } | Stop-Process -Force
}
