@echo off
title 2%%APK converter setup
powershell -NoProfile -ExecutionPolicy Bypass -Command "$c=[IO.File]::ReadAllText('%~f0'); $i=$c.IndexOf('#__PS__'+'BEGIN'); Invoke-Expression $c.Substring($i)"
exit /b
#__PS__BEGIN
$ErrorActionPreference = 'Stop'
$ExtensionId = 'mbcoohbfaaeljbpcgijpfglndcnpedcc'
$HostName = 'com.twopct.apk'
$Dest = Join-Path $env:LOCALAPPDATA '2pctAPK'
function Say($m, $c = 'Gray') { Write-Host $m -ForegroundColor $c }
$utf8 = New-Object Text.UTF8Encoding $false

$Files = @{}
$Files['convert-core.ps1'] = @'
# 2%APK - shared conversion logic (dot-sourced by xapk-to-apk.ps1 and host.ps1)
# Turns .xapk / .apkm / .apks bundles into a single installable .apk.
#   - One APK inside  -> extracted unchanged (original signature kept)
#   - Split APKs      -> merged with APKEditor, re-signed with uber-apk-signer

[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
Add-Type -AssemblyName System.IO.Compression.FileSystem
$ProgressPreference = 'SilentlyContinue'

# Chrome starts the helper with the PATH it had at launch, so Java installed afterwards
# wouldn't be found until Chrome restarts. Re-read PATH from the registry and look in
# the usual Java folders too.
$env:Path = [Environment]::GetEnvironmentVariable('Path', 'Machine') + ';' + [Environment]::GetEnvironmentVariable('Path', 'User')
if (-not (Get-Command java -ErrorAction SilentlyContinue)) {
    $javaDirs = @()
    if ($env:JAVA_HOME) { $javaDirs += (Join-Path $env:JAVA_HOME 'bin') }
    foreach ($root in "$env:ProgramFiles\Microsoft", "$env:ProgramFiles\Eclipse Adoptium", "$env:ProgramFiles\Java", "$env:ProgramFiles\Zulu") {
        if (Test-Path $root) { $javaDirs += Get-ChildItem $root -Directory -ErrorAction SilentlyContinue | ForEach-Object { Join-Path $_.FullName 'bin' } }
    }
    $hit = $javaDirs | Where-Object { Test-Path (Join-Path $_ 'java.exe') } | Select-Object -First 1
    if ($hit) { $env:Path = "$hit;$env:Path" }
}

function Get-2pctTool([string]$ToolsDir, [string]$Repo, [string]$Pattern, [string]$LocalName) {
    New-Item -ItemType Directory -Force -Path $ToolsDir | Out-Null
    $path = Join-Path $ToolsDir $LocalName
    if (Test-Path -LiteralPath $path) { return $path }
    $rel = Invoke-RestMethod -Uri "https://api.github.com/repos/$Repo/releases/latest" -Headers @{ 'User-Agent' = '2pctAPK' }
    $asset = $rel.assets | Where-Object { $_.name -match $Pattern } | Select-Object -First 1
    if (-not $asset) { throw "Couldn't find $LocalName in the latest $Repo release." }
    Invoke-WebRequest -Uri $asset.browser_download_url -OutFile $path -UseBasicParsing
    return $path
}

function Get-2pctTools([string]$ToolsDir) {
    @{
        Editor = Get-2pctTool $ToolsDir 'REAndroid/APKEditor' '^APKEditor.*\.jar$' 'APKEditor.jar'
        Signer = Get-2pctTool $ToolsDir 'patrickfav/uber-apk-signer' '^uber-apk-signer.*\.jar$' 'uber-apk-signer.jar'
    }
}

function Test-2pctJava { [bool](Get-Command java -ErrorAction SilentlyContinue) }

# Runs a native command without PowerShell turning its stderr into errors. Returns @{Code; Output}.
function Invoke-2pctNative([string]$Exe, [string[]]$ArgList) {
    $prev = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        $out = & $Exe @ArgList 2>&1 | Out-String
        return @{ Code = $LASTEXITCODE; Output = $out }
    } finally { $ErrorActionPreference = $prev }
}

function Get-2pctOutPath([string]$Dir, [string]$Base) {
    $out = Join-Path $Dir "$Base.apk"
    $i = 2
    while (Test-Path -LiteralPath $out) { $out = Join-Path $Dir "$Base ($i).apk"; $i++ }
    return $out
}

# Returns a hashtable: ok, apk, resigned, obb, error, log
function Invoke-2pctConvert {
    param([string]$InPath, [string]$ToolsDir, [switch]$Quiet)

    $log = New-Object System.Collections.Generic.List[string]
    function L([string]$m, [string]$c = 'Gray') { $log.Add($m); if (-not $Quiet) { Write-Host $m -ForegroundColor $c } }
    $result = @{ ok = $false; apk = $null; resigned = $false; obb = $null; error = $null; log = '' }

    $work = $null
    try {
        if (-not (Test-Path -LiteralPath $InPath)) { throw "File not found: $InPath" }
        $item = Get-Item -LiteralPath $InPath
        $base = [IO.Path]::GetFileNameWithoutExtension($item.Name)
        $dir  = $item.DirectoryName
        L "=== $($item.Name) ===" 'White'

        $zip = [IO.Compression.ZipFile]::OpenRead($item.FullName)
        try {
            $entries = @($zip.Entries)
            # Already a real APK (has AndroidManifest.xml at the root)?
            if ($entries | Where-Object { $_.FullName -eq 'AndroidManifest.xml' }) {
                if ($item.Extension -ieq '.apk') { $result.apk = $item.FullName }
                else {
                    $out = Get-2pctOutPath $dir $base
                    Copy-Item -LiteralPath $item.FullName -Destination $out
                    $result.apk = $out
                }
                L "It's already an APK." 'Green'
                $result.ok = $true
                return $result
            }

            $apks = @($entries | Where-Object { $_.FullName -match '\.apk$' -and $_.FullName -notmatch '/' })
            $obbs = @($entries | Where-Object { $_.FullName -match '^Android/obb/.+' -and $_.Name })
            if ($apks.Count -eq 0) { throw "No APK files found inside. Is this really an .xapk/.apkm/.apks?" }

            if ($obbs.Count) {
                $obbDir = Join-Path $dir "$base - obb"
                foreach ($e in $obbs) {
                    $dest = Join-Path $obbDir ($e.FullName -replace '^Android/obb/', '')
                    New-Item -ItemType Directory -Force -Path (Split-Path $dest) | Out-Null
                    [IO.Compression.ZipFileExtensions]::ExtractToFile($e, $dest, $true)
                }
                $result.obb = $obbDir
                L "Game data (OBB) saved to: $obbDir  (copy its contents to /sdcard/Android/obb/)" 'Yellow'
            }

            $out = Get-2pctOutPath $dir $base
            if ($apks.Count -eq 1) {
                [IO.Compression.ZipFileExtensions]::ExtractToFile($apks[0], $out, $false)
                L "Only one APK inside: extracted it unchanged (original signature)." 'Green'
                $result.apk = $out
                $result.ok = $true
                return $result
            }

            L "Found $($apks.Count) split APKs. Merging into one..." 'Cyan'
            if (-not (Test-2pctJava)) { $result.error = 'JAVA_MISSING'; return $result }
            $tools = Get-2pctTools $ToolsDir

            $work = Join-Path $env:TEMP ("2pctAPK_" + [guid]::NewGuid().ToString('N'))
            $splits = Join-Path $work 'splits'
            New-Item -ItemType Directory -Force -Path $splits | Out-Null
            foreach ($e in $apks) { [IO.Compression.ZipFileExtensions]::ExtractToFile($e, (Join-Path $splits $e.Name), $true) }
        } finally { $zip.Dispose() }

        $merged = Join-Path $work 'merged.apk'
        $r = Invoke-2pctNative 'java' @('-jar', $tools.Editor, 'm', '-i', $splits, '-o', $merged, '-f')
        $log.Add($r.Output)
        if ($r.Code -ne 0 -or -not (Test-Path -LiteralPath $merged)) { throw "APKEditor couldn't merge the split APKs." }

        L "Signing..." 'Cyan'
        $r = Invoke-2pctNative 'java' @('-jar', $tools.Signer, '-a', $merged, '--allowResign', '--overwrite')
        $log.Add($r.Output)
        if ($r.Code -ne 0) { throw "uber-apk-signer couldn't sign the merged APK." }

        Move-Item -LiteralPath $merged -Destination $out
        L "Saved: $out" 'Green'
        L "Note: re-signed with a new key. Uninstall any Play Store copy before installing." 'Yellow'
        $result.apk = $out
        $result.resigned = $true
        $result.ok = $true
        return $result
    } catch {
        $result.error = $_.Exception.Message
        L "Failed: $($result.error)" 'Red'
        return $result
    } finally {
        if ($work) { Remove-Item -LiteralPath $work -Recurse -Force -ErrorAction SilentlyContinue }
        $result.log = ($log -join "`n")
    }
}
'@
$Files['host.ps1'] = @'
# 2%APK - Chrome native messaging helper.
# Chrome starts this (via host.bat), sends one JSON message on stdin, and reads one reply on stdout.
# Nothing else may be written to stdout, so all conversion output is captured, not printed.

$ErrorActionPreference = 'Stop'
$Root = Split-Path -Parent $MyInvocation.MyCommand.Path
. (Join-Path $Root 'convert-core.ps1')

function Read-Exact([IO.Stream]$s, [int]$n) {
    $buf = New-Object byte[] $n
    $got = 0
    while ($got -lt $n) {
        $r = $s.Read($buf, $got, $n - $got)
        if ($r -le 0) { throw "stdin closed" }
        $got += $r
    }
    return $buf
}

function Read-Message {
    $in = [Console]::OpenStandardInput()
    $len = [BitConverter]::ToInt32((Read-Exact $in 4), 0)
    $json = [Text.Encoding]::UTF8.GetString((Read-Exact $in $len))
    return $json | ConvertFrom-Json
}

function Send-Message($obj) {
    $bytes = [Text.Encoding]::UTF8.GetBytes(($obj | ConvertTo-Json -Compress -Depth 4))
    $out = [Console]::OpenStandardOutput()
    $out.Write([BitConverter]::GetBytes([int]$bytes.Length), 0, 4)
    $out.Write($bytes, 0, $bytes.Length)
    $out.Flush()
}

try {
    $msg = Read-Message
    switch ($msg.action) {
        'ping' {
            Send-Message @{ ok = $true; version = '2.0'; java = (Test-2pctJava) }
        }
        'convert' {
            $r = Invoke-2pctConvert -InPath $msg.path -ToolsDir (Join-Path $Root 'tools') -Quiet
            Send-Message $r
        }
        'reveal' {
            if (Test-Path -LiteralPath $msg.path) {
                Start-Process explorer.exe -ArgumentList "/select,`"$($msg.path)`""
                Send-Message @{ ok = $true }
            } else {
                Send-Message @{ ok = $false; error = 'File not found' }
            }
        }
        default { Send-Message @{ ok = $false; error = "Unknown action: $($msg.action)" } }
    }
} catch {
    try { Send-Message @{ ok = $false; error = $_.Exception.Message } } catch {}
}
'@

try {
    Say "2%APK converter setup" White
    Say "---------------------"

    # 1. Write the helper files
    New-Item -ItemType Directory -Force -Path $Dest | Out-Null
    foreach ($k in $Files.Keys) { [IO.File]::WriteAllText((Join-Path $Dest $k), ($Files[$k] -replace "`r?`n", "`r`n"), $utf8) }
    $hostBat = Join-Path $Dest 'host.bat'
    [IO.File]::WriteAllText($hostBat, "@echo off`r`npowershell.exe -NoProfile -NonInteractive -ExecutionPolicy Bypass -File `"%~dp0host.ps1`"`r`n", [Text.Encoding]::ASCII)
    . (Join-Path $Dest 'convert-core.ps1')
    Say "Helper installed to $Dest" Green

    # 2. Register it with Chrome, Edge and Brave
    $manifestPath = Join-Path $Dest "$HostName.json"
    $manifest = [ordered]@{
        name            = $HostName
        description     = '2%APK XAPK to APK converter'
        path            = $hostBat
        type            = 'stdio'
        allowed_origins = @("chrome-extension://$ExtensionId/")
    } | ConvertTo-Json
    [IO.File]::WriteAllText($manifestPath, $manifest, $utf8)
    foreach ($browser in 'Google\Chrome', 'Microsoft\Edge', 'BraveSoftware\Brave-Browser') {
        $key = "HKCU:\Software\$browser\NativeMessagingHosts\$HostName"
        New-Item -Path $key -Force | Out-Null
        Set-Item -Path $key -Value $manifestPath
    }
    Say "Registered with Chrome, Edge and Brave." Green

    # 3. Java (needed to merge apps that come as split APKs)
    if (Test-2pctJava) {
        Say "Java found." Green
    } elseif (Get-Command winget -ErrorAction SilentlyContinue) {
        Say "Installing Java (Microsoft OpenJDK 21), needed for apps that come as split APKs..." Cyan
        winget install --id Microsoft.OpenJDK.21 -e --silent --accept-source-agreements --accept-package-agreements
        . (Join-Path $Dest 'convert-core.ps1')
        if (Test-2pctJava) { Say "Java installed." Green } else { Say "Java install didn't finish. Get it from https://adoptium.net" Yellow }
    } else {
        Say "Java isn't installed. Get it from https://adoptium.net (needed only for split apps)." Yellow
    }

    # 4. Merge + sign tools
    Say "Downloading APKEditor and uber-apk-signer..." Cyan
    $null = Get-2pctTools (Join-Path $Dest 'tools')
    Say "Tools ready." Green

    Say ""
    Say "All set! Go back to the 2%APK popup. Your XAPK will convert automatically." Green
    Start-Sleep -Seconds 4
} catch {
    Say "Setup failed: $($_.Exception.Message)" Red
    Read-Host "Press Enter to close"
}
