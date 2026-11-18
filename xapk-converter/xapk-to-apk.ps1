# 2%APK - drag-and-drop XAPK to APK converter (used by xapk-to-apk.bat)
param([Parameter(ValueFromRemainingArguments = $true)][string[]]$Files)

$Here = Split-Path -Parent $MyInvocation.MyCommand.Path
. (Join-Path $Here 'convert-core.ps1')
$Tools = Join-Path $Here 'tools'

if (-not $Files -or $Files.Count -eq 0) {
    Write-Host "Drag one or more .xapk / .apkm / .apks files onto xapk-to-apk.bat" -ForegroundColor Yellow
} else {
    foreach ($f in $Files) {
        Write-Host ""
        $r = Invoke-2pctConvert -InPath $f -ToolsDir $Tools
        if ($r.error -eq 'JAVA_MISSING') {
            Write-Host "Java is needed to merge split APKs. Run install.bat (it can install Java), then try again." -ForegroundColor Yellow
        }
    }
}
Write-Host ""
Read-Host "Press Enter to close"
