# Pull the live quire.db + WAL out of one device's app sandbox, binary-safe.
# Usage:  powershell -File fetch-db.ps1 -serial <adb-serial> -label <name>
# Output: %TEMP%\quire-2phone\<label>\quire.db{,-wal}  (q.py reads that path).
# Why Start-Process: a git-bash pipe truncates adb's binary exec-out stream.
param(
    [Parameter(Mandatory = $true)][string]$serial,
    [Parameter(Mandatory = $true)][string]$label,
    [string]$package = "dev.quire.compose"
)
$dir = Join-Path $env:TEMP "quire-2phone\$label"
New-Item -ItemType Directory -Force -Path $dir | Out-Null
foreach ($f in @("quire.db", "quire.db-wal")) {
    $out = Join-Path $dir $f
    if (Test-Path $out) { Remove-Item $out -Force }
    $p = Start-Process -FilePath "adb" `
        -ArgumentList @("-s", $serial, "exec-out", "run-as", $package, "cat", "files/Quire/$f") `
        -RedirectStandardOutput $out -PassThru -NoNewWindow -Wait
    if ($p.ExitCode -ne 0) { Write-Error "pull $f failed (exit $($p.ExitCode))"; exit 1 }
}
$sz = (Get-Item (Join-Path $dir "quire.db")).Length
$wz = (Get-Item (Join-Path $dir "quire.db-wal")).Length
Write-Output "$label db=$sz wal=$wz"
