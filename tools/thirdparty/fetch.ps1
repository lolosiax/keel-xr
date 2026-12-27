<#
  按 tools/thirdparty/manifest.json 下载并校验第三方依赖到 .cache/thirdparty/<lib>/<version>。
  仓库不 vendor 上游源码/二进制；已存在且校验通过的缓存直接复用。
  用法：
    powershell -NoProfile -ExecutionPolicy Bypass -File tools/thirdparty/fetch.ps1 -Name rmlui,freetype,openvr
    powershell -NoProfile -ExecutionPolicy Bypass -File tools/thirdparty/fetch.ps1 -Name all
  可设置 HTTPS_PROXY 或传 -Proxy 走代理。
#>
param(
    [string]$Name = "",
    [string]$CacheRoot = "",
    [string]$Proxy = $env:HTTPS_PROXY
)

$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12

$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$repoRoot = (Resolve-Path (Join-Path $here '..\..')).Path
$manifest = Get-Content (Join-Path $here 'manifest.json') -Raw -Encoding UTF8 | ConvertFrom-Json
$allNames = @($manifest.libraries.PSObject.Properties.Name)
if (-not $Name -or $Name -eq 'all') {
    $names = $allNames
} else {
    $names = $Name -split ',' | ForEach-Object { $_.Trim() } | Where-Object { $_ }
}
if (-not $CacheRoot) {
    $CacheRoot = Join-Path $repoRoot '.cache\thirdparty'
}
$downloads = Join-Path $CacheRoot '_downloads'
New-Item -ItemType Directory -Force -Path $downloads | Out-Null

function Get-Sha256([string]$Path) {
    return (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant()
}

function Invoke-Download([string]$Url, [string]$OutFile) {
    if ($Proxy) {
        Invoke-WebRequest -Uri $Url -OutFile $OutFile -UseBasicParsing -Proxy $Proxy
    } else {
        Invoke-WebRequest -Uri $Url -OutFile $OutFile -UseBasicParsing
    }
}

function Get-LibArchivePath([string]$Lib, $Meta) {
    if ($Meta.kind -eq 'tar.gz') { return (Join-Path $downloads ("{0}-{1}.tar.gz" -f $Lib, $Meta.version)) }
    if ($Meta.kind -eq 'zip') { return (Join-Path $downloads ("{0}-{1}.zip" -f $Lib, $Meta.version)) }
    return (Join-Path $downloads ("{0}-{1}-{2}" -f $Lib, $Meta.version, [System.IO.Path]::GetFileName($Meta.file)))
}

function Test-LibReady([string]$Dir, $Meta) {
    if (-not (Test-Path -LiteralPath $Dir)) { return $false }
    if ($Meta.kind -eq 'tar.gz') {
        return (Test-Path -LiteralPath (Join-Path $Dir $Meta.check))
    }
    if ($Meta.kind -eq 'file') {
        $target = Join-Path $Dir $Meta.file
        if (-not (Test-Path -LiteralPath $target)) { return $false }
        return ((Get-Sha256 $target) -eq $Meta.sha256.ToLowerInvariant())
    }
    foreach ($prop in $Meta.entries.PSObject.Properties) {
        if (-not (Test-Path -LiteralPath (Join-Path $Dir $prop.Value))) { return $false }
    }
    return $true
}

foreach ($lib in $names) {
    if ($allNames -notcontains $lib) {
        throw ("manifest.json 中不存在依赖：{0}" -f $lib)
    }
    $meta = $manifest.libraries.$lib
    $dest = Join-Path $CacheRoot (Join-Path $lib $meta.version)
    if (Test-LibReady $dest $meta) {
        Write-Output $dest
        continue
    }

    $archive = Get-LibArchivePath $lib $meta
    $needDownload = $true
    if (Test-Path -LiteralPath $archive) {
        $item = Get-Item -LiteralPath $archive
        $hashOk = (Get-Sha256 $archive) -eq $meta.sha256.ToLowerInvariant()
        $sizeOk = (-not $meta.size) -or ($item.Length -eq [int64]$meta.size)
        if ($hashOk -and $sizeOk) {
            $needDownload = $false
        } else {
            Remove-Item -LiteralPath $archive -Force
        }
    }
    if ($needDownload) {
        Write-Host ("下载 {0} {1}: {2}" -f $lib, $meta.version, $meta.url)
        $tmpDownload = $archive + '.part'
        if (Test-Path -LiteralPath $tmpDownload) { Remove-Item -LiteralPath $tmpDownload -Force }
        Invoke-Download $meta.url $tmpDownload
        $actual = Get-Sha256 $tmpDownload
        if ($actual -ne $meta.sha256.ToLowerInvariant()) {
            Remove-Item -LiteralPath $tmpDownload -Force
            throw ("{0} SHA-256 不匹配：期望 {1}，实际 {2}" -f $lib, $meta.sha256, $actual)
        }
        Move-Item -LiteralPath $tmpDownload -Destination $archive -Force
    }

    $actualArchive = Get-Sha256 $archive
    if ($actualArchive -ne $meta.sha256.ToLowerInvariant()) {
        Remove-Item -LiteralPath $archive -Force
        throw ("{0} 缓存包 SHA-256 不匹配：期望 {1}，实际 {2}" -f $lib, $meta.sha256, $actualArchive)
    }

    if (Test-Path -LiteralPath $dest) { Remove-Item -LiteralPath $dest -Recurse -Force }
    New-Item -ItemType Directory -Force -Path $dest | Out-Null

    if ($meta.kind -eq 'tar.gz') {
        $tmp = Join-Path $CacheRoot ("_extract_{0}" -f $lib)
        if (Test-Path -LiteralPath $tmp) { Remove-Item -LiteralPath $tmp -Recurse -Force }
        New-Item -ItemType Directory -Force -Path $tmp | Out-Null
        $tar = Join-Path $env:SystemRoot 'System32\tar.exe'
        if (-not (Test-Path -LiteralPath $tar)) { $tar = 'tar.exe' }
        & $tar -xzf $archive -C $tmp
        if ($LASTEXITCODE -ne 0) { throw ("解压失败：{0}" -f $archive) }
        $top = Join-Path $tmp $meta.strip
        if (-not (Test-Path -LiteralPath $top)) { throw ("压缩包内缺少目录 {0}" -f $meta.strip) }
        Get-ChildItem -LiteralPath $top -Force | Move-Item -Destination $dest -Force
        Remove-Item -LiteralPath $tmp -Recurse -Force
    } elseif ($meta.kind -eq 'zip') {
        Add-Type -AssemblyName System.IO.Compression.FileSystem
        $zip = [System.IO.Compression.ZipFile]::OpenRead($archive)
        try {
            foreach ($prop in $meta.entries.PSObject.Properties) {
                $entry = $zip.Entries | Where-Object { $_.FullName -eq $prop.Name } | Select-Object -First 1
                if ($null -eq $entry) { throw ("压缩包内缺少 {0}" -f $prop.Name) }
                [System.IO.Compression.ZipFileExtensions]::ExtractToFile($entry, (Join-Path $dest $prop.Value), $true)
            }
        } finally {
            $zip.Dispose()
        }
    } else {
        $targetFile = Join-Path $dest $meta.file
        $targetParent = Split-Path -Parent $targetFile
        if ($targetParent) { New-Item -ItemType Directory -Force -Path $targetParent | Out-Null }
        Copy-Item -LiteralPath $archive -Destination $targetFile -Force
    }

    if (-not (Test-LibReady $dest $meta)) {
        throw ("解压/复制后校验失败：{0}" -f $dest)
    }
    foreach ($lf in @($meta.licenseFiles)) {
        $full = Join-Path $repoRoot $lf
        if (-not (Test-Path -LiteralPath $full)) {
            Write-Warning ("缺少许可证文本：{0}" -f $full)
        }
    }
    Write-Output $dest
}
