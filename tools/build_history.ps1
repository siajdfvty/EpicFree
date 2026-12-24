# 生成历史限免数据 assets\free_history.json
# 数据源：framesgames.com 的 Epic 历年免费游戏清单（2018-2026），缺失的最近几天手工补齐（与小黑盒/Epic 接口核对过）。
# 封面：Epic 商店 GraphQL 对脚本 IP 返回 403，改用 Steam 商店公开搜索接口按名字匹配 appid，取 header.jpg。
# 用法：pwsh -File build_history.ps1
$ErrorActionPreference = "Stop"
$ProgressPreference = "SilentlyContinue"

$root = Split-Path -Parent $PSScriptRoot                      # 仓库根目录
$outJson = Join-Path $root "android\assets\free_history.json"
$cacheFile = Join-Path $PSScriptRoot "history_cache.json"
$UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36'

# ---------- 1. 抓取并解析历年清单 ----------
$html = (Invoke-WebRequest -Uri 'https://framesgames.com/epic-games-store-free-games-list/' -TimeoutSec 30 -UseBasicParsing).Content
$tables = [regex]::Matches($html, '<table[\s\S]*?</table>')
$raw = @()
for ($k = 0; $k -lt 9; $k++) {                                # 前 9 张表 = 2018..2026，第 10 张是手游，不要
    foreach ($m in [regex]::Matches($tables[$k].Value, '<tr><td>([^<]*)</td><td>([^<]*)</td>')) {
        $d = $m.Groups[1].Value.Trim()
        $t = [System.Net.WebUtility]::HtmlDecode($m.Groups[2].Value.Trim())
        $dt = [datetime]::ParseExact($d, 'd MMM yyyy', [Globalization.CultureInfo]::InvariantCulture, [Globalization.DateTimeStyles]::AssumeUniversal)
        $raw += [pscustomobject]@{ title = $t; date = $dt }
    }
}
Write-Host "framesgames 解析到 $($raw.Count) 条"

# 清单更新到 12-22（UTC），把 12-23、12-24 两条按 Epic 当期接口/小黑盒补齐
$have = @{}
foreach ($x in $raw) { $have[$x.title + '|' + $x.date.ToString('yyyy-MM-dd')] = 1 }
foreach ($add in @(
        @{ title = 'Fortune Seller'; date = [datetime]'2026-12-23' },
        @{ title = 'Sea of Stars: Sunset Edition'; date = [datetime]'2026-12-24' }
    )) {
    if (-not $have.ContainsKey($add.title + '|' + $add.date.ToString('yyyy-MM-dd'))) { $raw += [pscustomobject]$add }
}

# UTC 16:00 开领 = 北京时间次日 00:00；去重
$items = @()
$seen = @{}
foreach ($x in $raw) {
    $key = $x.title + '|' + $x.date.ToString('yyyy-MM-dd')
    if ($seen.ContainsKey($key)) { continue }
    $seen[$key] = 1
    $start = [datetimeoffset]::new($x.date.Year, $x.date.Month, $x.date.Day, 16, 0, 0, [TimeSpan]::Zero).ToUnixTimeMilliseconds()
    $items += [pscustomobject]@{ title = $x.title; startMs = $start; endMs = 0; img = '' }
}
$items = $items | Sort-Object startMs
$distinctStarts = @($items | Select-Object -ExpandProperty startMs -Unique | Sort-Object)

# ---------- 2. Steam 封面匹配 ----------
if (Test-Path $cacheFile) {
    $loaded = Get-Content -Raw -Encoding UTF8 $cacheFile | ConvertFrom-Json -AsHashtable
    $cache = @{}
    foreach ($k in $loaded.Keys) { if ($null -ne $loaded[$k]) { $cache[$k] = $loaded[$k] } }   # 没命中的下次重试
} else { $cache = @{} }
$titles = @($items | Select-Object -ExpandProperty title -Unique)
$todoTitles = @($titles | Where-Object { -not $cache.ContainsKey($_) })
Write-Host "封面查询：共 $($titles.Count) 个标题，缓存命中 $($titles.Count - $todoTitles.Count)，待查 $($todoTitles.Count)"

if ($todoTitles.Count -gt 0) {
    $results = $todoTitles | ForEach-Object -Parallel {
        $kw = $_
        $UA = $using:UA
        function Norm([string]$s) {
            if ($null -eq $s) { return '' }
            $s = $s.ToLowerInvariant() -replace '&', ' and '
            $s = $s -replace '[^a-z0-9\u4e00-\u9fff]+', ' '
            return ($s -replace '\s+', ' ').Trim()
        }
        function Dice([string]$a, [string]$b) {
            if ($a.Length -lt 2 -or $b.Length -lt 2) { return 0.0 }
            $sa = @{}; for ($i = 0; $i -lt $a.Length - 1; $i++) { $g = $a.Substring($i, 2); $sa[$g] = 1 + [int]$sa[$g] }
            $sb = @{}; for ($i = 0; $i -lt $b.Length - 1; $i++) { $g = $b.Substring($i, 2); $sb[$g] = 1 + [int]$sb[$g] }
            $inter = 0
            foreach ($k in $sa.Keys) { if ($sb.ContainsKey($k)) { $inter += [Math]::Min($sa[$k], $sb[$k]) } }
            $total = ($a.Length - 1) + ($b.Length - 1)
            return 2.0 * $inter / $total
        }
        function Search([string]$term) {
            for ($try = 0; $try -lt 3; $try++) {
                try {
                    $u = 'https://store.steampowered.com/api/storesearch/?term=' + [uri]::EscapeDataString($term) + '&l=en&cc=US'
                    $r = Invoke-WebRequest -Uri $u -TimeoutSec 20 -UseBasicParsing -Headers @{ 'User-Agent' = $UA }
                    return @(($r.Content | ConvertFrom-Json).items)
                } catch { Start-Sleep -Milliseconds (600 + 600 * $try) }
            }
            return @()
        }
        function BadName([string]$name, [string]$kwNorm) {
            $n = ' ' + (Norm $name) + ' '
            foreach ($b in @(' soundtrack ', ' ost ', ' demo ', ' artbook ', ' art book ', ' supporter pack ', ' dlc ', ' season pass ', ' upgrade ', ' expansion ', ' digital art ', ' wallpaper ', ' beta ')) {
                if ($n.Contains($b) -and -not $kwNorm.Contains($b.Trim())) { return $true }
            }
            return $false
        }
        function BestOf($resList, [string]$orig) {
            $n1 = Norm $orig
            $best = $null; $bestScore = 0.0
            foreach ($it in @($resList)) {
                if ($null -eq $it -or -not $it.id) { continue }
                $name = [string]$it.name
                if (BadName $name $n1) { continue }
                $n2 = Norm $name
                if ($n2.Length -eq 0) { continue }
                $score = 0.0
                if ($n1 -eq $n2) { $score = 100.0 }
                else {
                    $pa = ' ' + $n1 + ' '; $pb = ' ' + $n2 + ' '
                    $shorter = if ($n1.Length -le $n2.Length) { $n1 } else { $n2 }
                    if ($shorter.Length -ge 4 -and ($pa.Contains($pb) -or $pb.Contains($pa))) { $score = 82.0 }
                    else { $score = 70.0 * (Dice $n1 $n2) }
                }
                if ($score -gt $bestScore) { $bestScore = $score; $best = [pscustomobject]@{ id = [string]$it.id; name = $name; score = $score } }
            }
            return $best
        }
        $variants = @($kw)
        $v2 = ($kw -replace '(?i)\s*[-–:]?\s*(digital deluxe|deluxe|standard|ultimate|definitive|complete|gold|enhanced|premium|game of the year|anniversary|collector''s)\s+edition\b', '').Trim()
        if ($v2.Length -gt 0 -and $v2 -ne $kw) { $variants += $v2 }
        if ($kw -match '\s[-–:]\s') {
            $v3 = (($kw -split '\s[-–:]\s')[0]).Trim()
            if ($v3.Length -gt 0 -and $variants -notcontains $v3) { $variants += $v3 }
        }
        if ($kw -match '\s\|\s') {
            $v4 = (($kw -split '\s\|\s')[0]).Trim()
            if ($v4.Length -gt 0 -and $variants -notcontains $v4) { $variants += $v4 }
        }
        $res = $null
        foreach ($v in $variants) {
            $r = Search $v
            $b = BestOf $r $kw
            if ($b -and $b.score -ge 80) { $res = $b; break }
            if ($b -and (-not $res -or $b.score -gt $res.score)) { $res = $b }
        }
        if ($res -and $res.score -ge 50) { return [pscustomobject]@{ title = $kw; hit = $res } }
        return [pscustomobject]@{ title = $kw; hit = $null }
    } -ThrottleLimit 3

    $hitCount = 0
    foreach ($x in $results) {
        if ($x.hit) {
            $cache[$x.title] = [pscustomobject]@{ id = $x.hit.id; name = $x.hit.name; score = [Math]::Round($x.hit.score, 1) }
            $hitCount++
        } else {
            $cache[$x.title] = $null
        }
    }
    Write-Host "本次命中 $hitCount / $($todoTitles.Count)"
    $cache | ConvertTo-Json -Depth 5 | Set-Content -Encoding UTF8 $cacheFile
}

# ---------- 3. 拼 JSON ----------
function JStr([string]$s) { return ($s | ConvertTo-Json -Compress) }
$sbJson = New-Object System.Text.StringBuilder
[void]$sbJson.Append('{"updated":"2026-12-25","source":"framesgames.com archive + Steam appid covers","items":[')
$withImg = 0; $first = $true
foreach ($it in $items) {
    $h = $cache[$it.title]
    $img = ''
    if ($h -and $h.id) {
        $img = if ($h.img) { [string]$h.img } else { "https://cdn.akamai.steamstatic.com/steam/apps/$($h.id)/header.jpg" }
        $withImg++
    }
    # 结束时间 = 下一个开领日；没有下一个就 +7 天
    $next = $null
    foreach ($s in $distinctStarts) { if ($s -gt $it.startMs) { $next = $s; break } }
    $end = if ($null -ne $next) { [long]$next } else { [long]($it.startMs + 7L * 24 * 3600 * 1000) }
    if ($it.title -eq 'Sea of Stars: Sunset Edition') { $end = [long]($it.startMs + 24L * 3600 * 1000) }   # 圣诞每日限免，次日 00:00 结束
    if (-not $first) { [void]$sbJson.Append(',') }
    $first = $false
    [void]$sbJson.Append('[' + (JStr $it.title) + ',' + $it.startMs + ',' + $end + ',' + (JStr $img) + ']')
}
[void]$sbJson.Append(']}')
$dir = Split-Path -Parent $outJson
if (-not (Test-Path $dir)) { New-Item -ItemType Directory -Force -Path $dir | Out-Null }
[System.IO.File]::WriteAllText($outJson, $sbJson.ToString(), (New-Object System.Text.UTF8Encoding($false)))
$kb = [math]::Round((Get-Item $outJson).Length / 1KB, 1)
Write-Host "写出 $outJson ($kb KB)  条目 $($items.Count)  带封面 $withImg"