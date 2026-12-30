param([string]$Tag = 'compact', [int]$W = 854, [int]$H = 480, [string]$Mode = 'all', [string]$Scroll = '')
Add-Type -TypeDefinition @"
using System;
using System.Runtime.InteropServices;
using System.Text;
public static class UiTourWin {
  public delegate bool EnumWindowsProc(IntPtr hWnd, IntPtr lParam);
  [DllImport("user32.dll")] public static extern bool EnumWindows(EnumWindowsProc cb, IntPtr lParam);
  [DllImport("user32.dll")] public static extern bool IsWindowVisible(IntPtr hWnd);
  [DllImport("user32.dll", CharSet=CharSet.Unicode)] public static extern int GetWindowText(IntPtr hWnd, StringBuilder sb, int max);
  [DllImport("user32.dll")] public static extern bool SetWindowPos(IntPtr hWnd, IntPtr after, int x, int y, int cx, int cy, uint flags);
  public static void Hide() {
    EnumWindows((h, l) => {
      if (!IsWindowVisible(h)) return true;
      var sb = new StringBuilder(256); GetWindowText(h, sb, 256);
      if (sb.ToString().StartsWith("Minecraft*")) { SetWindowPos(h, IntPtr.Zero, -5000, -5000, 0, 0, 0x31); }
      return true;
    }, IntPtr.Zero);
  }
}
"@
function Read-Shared([string]$path) {
  if (-not (Test-Path -LiteralPath $path)) { return "" }
  try {
    $fs = [System.IO.File]::Open($path, 'Open', 'Read', 'ReadWrite, Delete')
    $sr = New-Object System.IO.StreamReader($fs)
    $txt = $sr.ReadToEnd(); $sr.Close(); $fs.Close(); return $txt
  } catch { return "" }
}
$root = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$opt = Join-Path $root 'minecraft-adapters\fabric-26.3\run\options.txt'
$t = [System.IO.File]::ReadAllText($opt)
$t = [regex]::Replace($t, '(?m)^guiScale:.*$', 'guiScale:2')
$t = [regex]::Replace($t, '(?m)^soundCategory_music:.*$', 'soundCategory_music:0.0')
if ($t -notmatch '(?m)^soundCategory_music:') { $t = "soundCategory_music:0.0`n" + $t }
$t = [regex]::Replace($t, '(?m)^overrideWidth:.*$', "overrideWidth:$W")
$t = [regex]::Replace($t, '(?m)^overrideHeight:.*$', "overrideHeight:$H")
if ($t -match '(?m)^lang:') { $t = [regex]::Replace($t, '(?m)^lang:.*$', 'lang:ru_ru') } elseif ($t -match '(?m)^language:') { $t = [regex]::Replace($t, '(?m)^language:.*$', 'lang:ru_ru') } else { $t = "lang:ru_ru`n" + $t }
[System.IO.File]::WriteAllText($opt, $t, (New-Object System.Text.UTF8Encoding($false)))

$latest = Join-Path $root 'minecraft-adapters\fabric-26.3\run\logs\latest.log'
$console = Join-Path $root 'tests\logs\ui_tour_console.log'
$exitFile = Join-Path $root 'tests\logs\ui_tour_exit.txt'
$tourBat = Join-Path $root 'tests\ui_tour\run_tour.bat'
Remove-Item -LiteralPath $exitFile -ErrorAction SilentlyContinue
Remove-Item -LiteralPath $console -ErrorAction SilentlyContinue
Get-CimInstance Win32_Process -Filter "Name='java.exe'" | Where-Object { $_.CommandLine -like '*fabric-26.3*' -and $_.CommandLine -like '*KnotClient*' } | ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }
Start-Sleep -Milliseconds 800
Remove-Item -LiteralPath $latest -ErrorAction SilentlyContinue
$started = Get-Date
if ([string]::IsNullOrWhiteSpace($Scroll)) {
  Start-Process -FilePath 'cmd.exe' -ArgumentList '/c',$tourBat,$Tag,($Mode -replace ',','+') -WindowStyle Hidden | Out-Null
} else {
  Start-Process -FilePath 'cmd.exe' -ArgumentList '/c',$tourBat,$Tag,($Mode -replace ',','+'),$Scroll -WindowStyle Hidden | Out-Null
}
$done = $false; $deadline = $started.AddSeconds(420)
while ((Get-Date) -lt $deadline) {
  [UiTourWin]::Hide()
  $txt = Read-Shared $latest
  if ($txt -match 'ChatVoice tour: done') { $done = $true; break }
  if ($txt -match 'ChatVoice tour: screenshot failed|ChatVoice tour: cannot open') { break }
  if (Test-Path -LiteralPath $exitFile) {
    $st = Read-Shared $console
    if ($st -match 'BUILD FAILED|FAILURE:') { break }
  }
  Start-Sleep -Milliseconds 300
}
if ($done) {
  $wait = (Get-Date).AddSeconds(20)
  while ((Get-Date) -lt $wait -and -not (Test-Path -LiteralPath $exitFile)) { Start-Sleep -Milliseconds 300 }
}
Start-Sleep -Seconds 1
Write-Output ("tag=$Tag size=${W}x${H} done=$done elapsed=" + [int]((Get-Date) - $started).TotalSeconds)
$txt = Read-Shared $latest
if ($txt) { ($txt -split "`r?`n") | Where-Object { $_ -match 'ChatVoice tour' } | Select-Object -Last 14 | ForEach-Object { $_ } }
if (Test-Path -LiteralPath $exitFile) { Write-Output ("exit: " + (Read-Shared $exitFile).Trim()) } else { Write-Output 'exit: no exit marker' }
Get-CimInstance Win32_Process -Filter "Name='java.exe'" | Where-Object { $_.CommandLine -like '*fabric-26.3*' -and $_.CommandLine -like '*KnotClient*' } | ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }
Start-Sleep -Seconds 1
Get-ChildItem (Join-Path $root 'tests\results\ui-tour\screenshots') -ErrorAction SilentlyContinue | Select-Object Name, Length, LastWriteTime | Format-Table -AutoSize | Out-String -Width 200
