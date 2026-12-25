# 电脑接收服务：等待手机点击“上传到电脑 / 打开 ASR 结果 / 打开 Diar 结果”，
# 经 adb reverse 收下本轮 ASR、Diar 报告，并打开对应页面。
param(
    [string]$Device = "",
    [int]$Port = 18766
)

$ErrorActionPreference = "Stop"
$projectRoot = Split-Path -Parent $PSScriptRoot
$outRoot = Join-Path $projectRoot "eval-runs"
New-Item -ItemType Directory -Force -Path $outRoot | Out-Null

function Get-AdbDevice([string]$preferred) {
    if ($preferred) { return $preferred }
    $lines = & adb devices
    $serials = @()
    foreach ($line in $lines) {
        if ($line -match "^(\S+)\s+device$") {
            $serials += $Matches[1]
        }
    }
    if ($serials.Count -eq 1) { return $serials[0] }
    if ($serials.Count -eq 0) { throw "没有已连接的 adb 设备" }
    throw "连接了多台设备，请用 -Device 指定序列号: $($serials -join ', ')"
}

$Device = Get-AdbDevice $Device
& adb -s $Device reverse "tcp:$Port" "tcp:$Port" | Out-Null
Write-Host "adb reverse tcp:$Port -> tcp:$Port  device=$Device"
Write-Host "保存目录: $outRoot"
Write-Host "等待手机上传..."

# adb reverse 可能在设备重连后丢失，接收期间定期重新建立通道
$reverseJob = Start-Job -ScriptBlock {
    param($Device, $Port)
    while ($true) {
        adb -s $Device reverse "tcp:$Port" "tcp:$Port" | Out-Null
        Start-Sleep -Seconds 5
    }
} -ArgumentList $Device, $Port

$listener = [System.Net.Sockets.TcpListener]::new([System.Net.IPAddress]::Loopback, $Port)
$listener.Start()

function Read-HttpRequest([System.Net.Sockets.NetworkStream]$stream) {
    $buffer = New-Object byte[] 1
    $headerBytes = New-Object System.Collections.Generic.List[byte]
    while ($true) {
        $read = $stream.Read($buffer, 0, 1)
        if ($read -le 0) { throw "连接已关闭" }
        $headerBytes.Add($buffer[0])
        $count = $headerBytes.Count
        if ($count -ge 4 -and
            $headerBytes[$count - 4] -eq 13 -and
            $headerBytes[$count - 3] -eq 10 -and
            $headerBytes[$count - 2] -eq 13 -and
            $headerBytes[$count - 1] -eq 10) {
            break
        }
        if ($count -gt 65536) { throw "请求头过长" }
    }

    $headerText = [System.Text.Encoding]::ASCII.GetString($headerBytes.ToArray())
    $lines = $headerText -split "`r`n"
    $requestLine = $lines[0]
    $parts = $requestLine -split " "
    if ($parts.Count -lt 2) { throw "无效请求: $requestLine" }

    $contentLength = 0L
    foreach ($line in $lines) {
        if ($line -match "^(?i)Content-Length:\s*(\d+)\s*$") {
            $contentLength = [int64]$Matches[1]
        }
    }

    $body = New-Object byte[] $contentLength
    $offset = 0
    while ($offset -lt $contentLength) {
        $read = $stream.Read($body, $offset, [int]($contentLength - $offset))
        if ($read -le 0) { throw "请求体不完整" }
        $offset += $read
    }

    return @{
        Method = $parts[0]
        Path = $parts[1]
        Body = $body
    }
}

function ConvertTo-HtmlText([string]$text) {
    if ($null -eq $text) { return "" }
    return [System.Net.WebUtility]::HtmlEncode($text)
}

function Get-EvalRuns([string]$outRoot) {
    return @(Get-ChildItem -Path $outRoot -Directory |
        Where-Object { $_.Name -match "^[0-9]{8}-[0-9]{6}(-[0-9]+)?$" -and (Test-Path (Join-Path $_.FullName "report.html")) } |
        Sort-Object Name -Descending)
}

function Format-RunStamp([string]$name) {
    if ($name -match "^([0-9]{4})([0-9]{2})([0-9]{2})-([0-9]{2})([0-9]{2})([0-9]{2})(?:-([0-9]+))?$") {
        $stamp = "$($Matches[1])-$($Matches[2])-$($Matches[3]) $($Matches[4]):$($Matches[5]):$($Matches[6])"
        if ($Matches[7]) { $stamp = "$stamp #$($Matches[7])" }
        return $stamp
    }
    return $name
}

function Read-RunText([string]$path) {
    if (-not (Test-Path -LiteralPath $path)) { return "" }
    return [System.IO.File]::ReadAllText($path, [System.Text.Encoding]::UTF8)
}

function Read-RunMeta($run) {
    $meta = @{
        Stamp = Format-RunStamp $run.Name
        Model = ""
        Duration = ""
        Kind = ""
        Asr = Read-RunText (Join-Path $run.FullName "asr.txt")
        Diar = Read-RunText (Join-Path $run.FullName "diar.txt")
        Fusion = Read-RunText (Join-Path $run.FullName "fusion.txt")
    }
    $jsonPath = Join-Path $run.FullName "results.json"
    if (Test-Path $jsonPath) {
        $json = [System.IO.File]::ReadAllText($jsonPath, [System.Text.Encoding]::UTF8) | ConvertFrom-Json
        $meta.Model = [string]$json.asrModel
        $meta.Duration = "{0:N1} s" -f [double]$json.durationSec
        $asr = if ($json.runAsr) { "ASR" } else { "" }
        $diar = if ($json.runDiar) { "Diar" } else { "" }
        $meta.Kind = (@($asr, $diar) | Where-Object { $_ }) -join " + "
    }
    return $meta
}

function Write-EvalPage([string]$path, [string]$html) {
    [System.IO.File]::WriteAllText($path, $html, [System.Text.UTF8Encoding]::new($false))
    return $path
}

function Write-EvalIndex([string]$outRoot) {
    $runs = Get-EvalRuns $outRoot

    $rows = New-Object System.Collections.Generic.List[string]
    foreach ($run in $runs) {
        $meta = Read-RunMeta $run
        $rows.Add(@"
      <tr>
        <td><a href="$($run.Name)/report.html">$($meta.Stamp)</a></td>
        <td>$(ConvertTo-HtmlText $meta.Kind)</td>
        <td>$(ConvertTo-HtmlText $meta.Model)</td>
        <td>$(ConvertTo-HtmlText $meta.Duration)</td>
        <td><a href="$($run.Name)/asr.html">打开 ASR 结果</a></td>
        <td><a href="$($run.Name)/diar.html">打开 Diar 结果</a></td>
      </tr>
"@)
    }

    $html = @"
<!doctype html>
<html lang="zh-CN">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <title>评测结果</title>
  <style>
    :root { color-scheme: dark; --bg:#1a1a1a; --text:#e0e0e0; --muted:#888; --border:#333; --th:#2c2c2c; }
    body { font-family: ui-monospace, Consolas, monospace; background: var(--bg); color: var(--text); margin: 0; padding: 1.5rem 2rem 3rem; }
    h1 { font-size: 1.4em; margin-top: 0; }
    .meta { color: var(--muted); font-size: 0.9em; }
    table { border-collapse: collapse; width: 100%; margin-top: 1rem; }
    th, td { padding: 8px 10px; text-align: left; border-bottom: 1px solid var(--border); }
    th { background: var(--th); }
    a { color: #6cf; }
  </style>
</head>
<body>
  <h1>评测结果</h1>
  <div class="meta">共 $($runs.Count) 轮。评测指标待定。可对比每一次的 ASR / Diar 结果。</div>
  <div class="meta"><a href="asr-compare.html">对比全部 ASR 结果</a> &nbsp;·&nbsp; <a href="diar-compare.html">对比全部 Diar 结果</a></div>
  <table>
    <thead>
      <tr><th>时间</th><th>内容</th><th>ASR 模型</th><th>时长</th><th>ASR</th><th>Diar</th></tr>
    </thead>
    <tbody>
$($rows -join "`n")
    </tbody>
  </table>
</body>
</html>
"@
    $null = Write-AsrCompare $outRoot
    $null = Write-DiarCompare $outRoot
    return Write-EvalPage (Join-Path $outRoot "index.html") $html
}

function Write-CompareColumns([string]$outRoot, [string]$title, [string]$kind) {
    $runs = Get-EvalRuns $outRoot
    $headers = New-Object System.Collections.Generic.List[string]
    $metaRows = New-Object System.Collections.Generic.List[string]
    $bodyRows = New-Object System.Collections.Generic.List[string]
    $headers.Add("<th>项目</th>")
    foreach ($run in $runs) {
        $meta = Read-RunMeta $run
        $headers.Add("<th><a href=`"$($run.Name)/$kind.html`">$($meta.Stamp)</a></th>")
    }
    $modelCells = New-Object System.Collections.Generic.List[string]
    $durationCells = New-Object System.Collections.Generic.List[string]
    $kindCells = New-Object System.Collections.Generic.List[string]
    $modelCells.Add("<td>ASR 模型</td>")
    $durationCells.Add("<td>时长</td>")
    $kindCells.Add("<td>内容</td>")
    foreach ($run in $runs) {
        $meta = Read-RunMeta $run
        $modelCells.Add("<td>$(ConvertTo-HtmlText $meta.Model)</td>")
        $durationCells.Add("<td>$(ConvertTo-HtmlText $meta.Duration)</td>")
        $kindCells.Add("<td>$(ConvertTo-HtmlText $meta.Kind)</td>")
    }
    $metaRows.Add("<tr>$($modelCells -join '')</tr>")
    $metaRows.Add("<tr>$($durationCells -join '')</tr>")
    $metaRows.Add("<tr>$($kindCells -join '')</tr>")

    if ($kind -eq "asr") {
        $cells = New-Object System.Collections.Generic.List[string]
        $cells.Add("<td>ASR 文本</td>")
        foreach ($run in $runs) {
            $text = (Read-RunMeta $run).Asr
            if ([string]::IsNullOrWhiteSpace($text)) { $text = "（无 ASR 文本）" }
            $cells.Add("<td><pre>$(ConvertTo-HtmlText $text)</pre></td>")
        }
        $bodyRows.Add("<tr>$($cells -join '')</tr>")
    } else {
        $turnCells = New-Object System.Collections.Generic.List[string]
        $fusionCells = New-Object System.Collections.Generic.List[string]
        $turnCells.Add("<td>说话人分段</td>")
        $fusionCells.Add("<td>融合结果</td>")
        foreach ($run in $runs) {
            $meta = Read-RunMeta $run
            $turns = $meta.Diar
            $fusion = $meta.Fusion
            if ([string]::IsNullOrWhiteSpace($turns)) { $turns = "（无 Diar 分段）" }
            if ([string]::IsNullOrWhiteSpace($fusion)) { $fusion = "（无融合结果）" }
            $turnCells.Add("<td><pre>$(ConvertTo-HtmlText $turns)</pre></td>")
            $fusionCells.Add("<td><pre>$(ConvertTo-HtmlText $fusion)</pre></td>")
        }
        $bodyRows.Add("<tr>$($turnCells -join '')</tr>")
        $bodyRows.Add("<tr>$($fusionCells -join '')</tr>")
    }

    $html = @"
<!doctype html>
<html lang="zh-CN">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <title>$title</title>
  <style>
    :root { color-scheme: dark; --bg:#1a1a1a; --text:#e0e0e0; --muted:#888; --border:#333; --th:#2c2c2c; }
    body { font-family: ui-monospace, Consolas, monospace; background: var(--bg); color: var(--text); margin: 0; padding: 1.5rem 2rem 3rem; }
    h1 { font-size: 1.4em; margin-top: 0; }
    .meta { color: var(--muted); font-size: 0.9em; }
    table { border-collapse: collapse; width: 100%; margin-top: 1rem; }
    th, td { padding: 8px 10px; text-align: left; border-bottom: 1px solid var(--border); vertical-align: top; }
    th { background: var(--th); white-space: nowrap; }
    pre { white-space: pre-wrap; margin: 0; }
    a { color: #6cf; }
  </style>
</head>
<body>
  <div class="meta"><a href="index.html">全部结果</a></div>
  <h1>$title</h1>
  <div class="meta">共 $($runs.Count) 轮。评测指标待定。每一列是设备上的一次结果。</div>
  <table>
    <thead>
      <tr>$($headers -join '')</tr>
    </thead>
    <tbody>
$($metaRows -join "`n")
$($bodyRows -join "`n")
    </tbody>
  </table>
</body>
</html>
"@
    return $html
}

function Write-AsrCompare([string]$outRoot) {
    $html = Write-CompareColumns $outRoot "ASR 结果对比" "asr"
    return Write-EvalPage (Join-Path $outRoot "asr-compare.html") $html
}

function Write-DiarCompare([string]$outRoot) {
    $html = Write-CompareColumns $outRoot "Diar 结果对比" "diar"
    return Write-EvalPage (Join-Path $outRoot "diar-compare.html") $html
}

function Write-HttpResponse([System.Net.Sockets.NetworkStream]$stream, [int]$code, [string]$text) {
    $reason = if ($code -eq 200) { "OK" } else { "Bad Request" }
    $body = [System.Text.Encoding]::UTF8.GetBytes($text)
    $header = "HTTP/1.1 $code $reason`r`nContent-Type: text/plain; charset=utf-8`r`nContent-Length: $($body.Length)`r`nConnection: close`r`n`r`n"
    $headerBytes = [System.Text.Encoding]::ASCII.GetBytes($header)
    $stream.Write($headerBytes, 0, $headerBytes.Length)
    $stream.Write($body, 0, $body.Length)
    $stream.Flush()
}

function Open-EvalPage([string]$path) {
    if (-not (Test-Path -LiteralPath $path)) {
        throw "找不到页面: $path"
    }
    Write-Host "打开: $path"
    Start-Process $path
}

try {
    while ($true) {
        $client = $listener.AcceptTcpClient()
        $stream = $client.GetStream()
        try {
            $req = Read-HttpRequest $stream
            $path = [System.Uri]::UnescapeDataString($req.Path)
            if ($req.Method -eq "POST" -and $path -eq "/eval/done") {
                $index = Write-EvalIndex $outRoot
                Write-HttpResponse $stream 200 "ok"
                Open-EvalPage $index
                continue
            }
            if ($req.Method -eq "POST" -and $path -eq "/eval/open/asr") {
                $null = Write-EvalIndex $outRoot
                $page = Join-Path $outRoot "asr-compare.html"
                Write-HttpResponse $stream 200 "ok"
                Open-EvalPage $page
                continue
            }
            if ($req.Method -eq "POST" -and $path -eq "/eval/open/diar") {
                $null = Write-EvalIndex $outRoot
                $page = Join-Path $outRoot "diar-compare.html"
                Write-HttpResponse $stream 200 "ok"
                Open-EvalPage $page
                continue
            }
            if ($req.Method -eq "POST" -and $path -match "^/eval/open/([0-9]{8}-[0-9]{6}(?:-[0-9]+)?)/(asr|diar)$") {
                $runId = $Matches[1]
                $kind = $Matches[2]
                $null = Write-EvalIndex $outRoot
                $page = Join-Path (Join-Path $outRoot $runId) "$kind.html"
                Write-HttpResponse $stream 200 "ok"
                Open-EvalPage $page
                continue
            }
            if ($req.Method -ne "POST" -or $path -notmatch "^/eval/([0-9]{8}-[0-9]{6}(?:-[0-9]+)?)/([^/]+)$") {
                Write-HttpResponse $stream 400 "unsupported request"
                continue
            }

            $runId = $Matches[1]
            $name = $Matches[2]
            $runDir = Join-Path $outRoot $runId
            New-Item -ItemType Directory -Force -Path $runDir | Out-Null

            if ($name -notmatch "^(report\.html|asr\.html|diar\.html|asr\.txt|diar\.txt|fusion\.txt|results\.json|audio\.wav)$") {
                Write-HttpResponse $stream 400 "unexpected file"
                continue
            }

            $dest = Join-Path $runDir $name
            [System.IO.File]::WriteAllBytes($dest, $req.Body)
            Write-HttpResponse $stream 200 "saved $name"
            Write-Host "已保存 $runId/$name ($($req.Body.Length) bytes)"
        }
        catch {
            try { Write-HttpResponse $stream 400 $_.Exception.Message } catch {}
            Write-Host "处理失败: $($_.Exception.Message)"
        }
        finally {
            $stream.Close()
            $client.Close()
        }
    }
}
finally {
    $listener.Stop()
    if ($reverseJob) {
        Stop-Job $reverseJob -ErrorAction SilentlyContinue
        Remove-Job $reverseJob -Force -ErrorAction SilentlyContinue
    }
}
