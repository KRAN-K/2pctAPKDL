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
