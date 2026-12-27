# 校验第三方依赖入库规范：仓库只允许 tools/thirdparty 清单/脚本/许可证，不允许上游源码或二进制入库。
$ErrorActionPreference = 'Stop'
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$repoRoot = (Resolve-Path (Join-Path $here '..')).Path
Set-Location $repoRoot

$manifestPath = Join-Path $here 'thirdparty/manifest.json'
$manifest = Get-Content $manifestPath -Raw -Encoding UTF8 | ConvertFrom-Json
$problems = @()

foreach ($prop in $manifest.libraries.PSObject.Properties) {
    $lib = $prop.Name
    $meta = $prop.Value
    foreach ($field in @('version', 'url', 'sha256', 'license')) {
        if (-not $meta.$field) { $problems += "manifest.json 的 $lib 缺少字段 $field" }
    }
    foreach ($lf in @($meta.licenseFiles)) {
        if (-not (Test-Path -LiteralPath (Join-Path $repoRoot $lf))) {
            $problems += "manifest.json 的 $lib 缺少许可证文件：$lf"
        }
    }
}

$tracked = & git ls-files
$forbidden = $tracked | Where-Object {
    $_ -match '(^|/)third_party/' -or
    $_ -match '^vrc-translate/native/whisper/' -or
    $_ -match '(^|/)openvr\.h$' -or
    $_ -match '(^|/)nlohmann/json\.hpp$'
}
foreach ($f in $forbidden) { $problems += "禁止入库的第三方文件：$f" }

if ($problems.Count -gt 0) {
    $problems | ForEach-Object { Write-Error $_ -ErrorAction Continue }
    exit 1
}
Write-Output ("第三方依赖检查通过：{0} 个清单条目，0 个违规入库文件" -f @($manifest.libraries.PSObject.Properties).Count)
