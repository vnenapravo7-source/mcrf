param([string]$CodecArchives, [string]$BuildRoot = [IO.Path]::GetTempPath())
$ErrorActionPreference = 'Stop'
$port = (Resolve-Path "$PSScriptRoot/../../../../work/steer-android-port").Path
$pin = Get-Content "$port/UPSTREAM_BASE.json" -Raw | ConvertFrom-Json
if ($pin.tag -cne 'v2.5.0' -or $pin.revision -cne '0f6b85d652f8573f3c3eacde0e709a0b8d12a154' -or
    $pin.tree -cne '7efb67fd54ad04ac89b29d3d974f10fafe9b5063' -or $pin.integrationMode -cne 'unmodified') {
    throw 'Unexpected Steer base'
}
# Do not resolve the Steer tag in the unrelated MCRF Git object database.
$stage = Join-Path $BuildRoot ("steer-" + [guid]::NewGuid().ToString('N').Substring(0,12))
New-Item -ItemType Directory -Path "$stage/source" | Out-Null
foreach ($area in 'src','tests','build','Android.bp','LICENSE','UPSTREAM_BASE.json') {
    Copy-Item -LiteralPath "$port/$area" -Destination "$stage/source" -Recurse
}
$project = "$stage/source/android-vpn"
New-Item -ItemType Directory -Path $project | Out-Null
foreach ($item in (Get-ChildItem "$port/android-vpn" -File -Force)) {
    if ($item.Name -match '\.(kts|py)$|^gradle.properties$') { Copy-Item $item.FullName $project }
}
foreach ($area in 'gradle','docker','tests') {
    Copy-Item -LiteralPath "$port/android-vpn/$area" -Destination $project -Recurse
}
foreach ($area in 'core','module-apk','module-spi','module-contract','integration-helper') {
    New-Item -ItemType Directory -Path "$project/$area" | Out-Null
    foreach ($item in (Get-ChildItem "$port/android-vpn/$area" -Force)) {
        if ($item.Name -in 'src','build.gradle.kts','consumer-rules.pro') {
            Copy-Item -LiteralPath $item.FullName -Destination "$project/$area" -Recurse
        }
    }
}
$python = (Get-Command python,python3 -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1).Source
if (!$python) { throw 'Python 3 is required' }
& $python "$project/verify_upstream.py"
if ($LASTEXITCODE) { throw 'Steer source mismatch' }
if ($CodecArchives) {
    New-Item -ItemType Directory -Path "$stage/inputs" | Out-Null
    # CMake verifies both archive digests before extraction.
    foreach ($archive in 'v5.9.4-stable.tar.gz','ngtcp2-1.25.0.tar.xz') {
        Copy-Item -LiteralPath "$CodecArchives/$archive" -Destination "$stage/inputs"
    }
}
$rows = @(Get-ChildItem $stage -Recurse -File | ForEach-Object {
    @{path=[IO.Path]::GetRelativePath($stage,$_.FullName); sha256=(Get-FileHash -LiteralPath $_.FullName).Hash.ToLowerInvariant(); bytes=$_.Length}
})
$rows | ConvertTo-Json | Set-Content "$stage/SOURCE_MANIFEST.json" -Encoding utf8
@{state='SOURCE_PREPARED_NOT_COMPILED'; revision=$pin.revision; manifestSha256=(Get-FileHash "$stage/SOURCE_MANIFEST.json").Hash.ToLowerInvariant()} |
    ConvertTo-Json | Set-Content "$stage/receipt.json" -Encoding utf8
Write-Output "P3_STEER_SOURCE=$stage"
