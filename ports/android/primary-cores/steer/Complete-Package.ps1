param([Parameter(Mandatory)][string]$NativeStage)
$ErrorActionPreference = 'Stop'
$stage = (Resolve-Path $NativeStage).Path
$receipt = Get-Content "$stage/receipt.json" -Raw | ConvertFrom-Json -AsHashtable
if (!$receipt.sourceStable -or $receipt.revision -cne '0f6b85d652f8573f3c3eacde0e709a0b8d12a154' -or
    $receipt.state -cnotin 'COMPILED_STEER_FIXTURE_PENDING','COMPILED_STEER_FIXTURE_VERIFIED') {
    throw 'Expected a Steer 2.5.0 native build'
}
$base = (Resolve-Path "$stage/..").Path
if ((Get-FileHash "$base/SOURCE_MANIFEST.json").Hash.ToLowerInvariant() -cne $receipt.sourceManifestSha256) {
    throw 'Source manifest changed'
}
foreach ($row in (Get-Content "$base/SOURCE_MANIFEST.json" -Raw | ConvertFrom-Json)) {
    if ((Get-FileHash -LiteralPath "$base/$($row.path)").Hash.ToLowerInvariant() -cne $row.sha256) {
        throw 'Frozen Steer input changed'
    }
}
# Build the matching Java classes and native library together. Retained
# runtime.aar files from the previous module require a different JNI ABI.
Push-Location "$base/source/android-vpn"
try {
    $gradleArgs = @('--no-daemon','-PsteerModule=true',':module-apk:assembleDebug')
    if (Test-Path "$base/inputs") { $gradleArgs += "-PsteerArchives=$base/inputs" }
    & java -classpath gradle/wrapper/gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain @gradleArgs
    if ($LASTEXITCODE) { throw 'Steer module debug build failed' }
    Copy-Item 'module-apk/build/outputs/apk/debug/module-apk-debug.apk' "$stage/module-apk-debug.apk"
    & "$PSScriptRoot/Complete-NoticeFiles.ps1" -NativeStage $stage
} finally { Pop-Location }
$receipt.apkBuilt = $true
$receipt.apkSha256 = (Get-FileHash "$stage/module-apk-debug.apk").Hash.ToLowerInvariant()
$receipt | ConvertTo-Json -Depth 14 | Set-Content "$stage/receipt.json" -Encoding utf8
Write-Output "STEER_DEBUG_APK=$stage/module-apk-debug.apk"
