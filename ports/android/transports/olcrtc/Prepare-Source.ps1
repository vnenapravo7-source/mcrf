param([Parameter(Mandatory)][string]$Upstream,[Parameter(Mandatory)][string]$AdapterUpstream)
$ErrorActionPreference='Stop'
$taskLock=(Get-Content -LiteralPath "$PSScriptRoot/../transport-lock.json" -Raw|ConvertFrom-Json).olcrtc
$taskUpstream=(Resolve-Path -LiteralPath $Upstream).Path
$taskAdapter=(Resolve-Path -LiteralPath $AdapterUpstream).Path
if($taskUpstream.Replace([char]92,[char]47) -notmatch '^D:/MCRF/Builds/Android/p3-olcrtc-upstream-[a-f0-9]{32}$' -or $taskAdapter.Replace([char]92,[char]47) -notmatch '^D:/MCRF/Builds/Android/p4-sstp-upstream-[a-f0-9]{32}$'){throw 'Exact owned pinned source copies required'}
if((& git -C $taskUpstream rev-parse HEAD).Trim() -cne $taskLock.commit -or (& git -C $taskUpstream status --porcelain --untracked-files=all)){throw 'Pinned clean OLC source required'}
# The adapter checkout is intentionally sparse. Its pinned commit object, not
# its absent working-tree files, supplies the GPL license copied below.
if((& git -C $taskAdapter rev-parse HEAD).Trim() -cne $taskLock.adapterCommit){throw 'Pinned adapter commit required'}
& git -C $taskAdapter cat-file -e 'HEAD:LICENSE';if($LASTEXITCODE -ne 0){throw 'Pinned adapter license blob required'}
$taskStage="D:/MCRF/Builds/Android/p3-olcrtc-source-$([guid]::NewGuid().ToString('N'))"
$taskModule="$taskStage/module";New-Item -ItemType Directory -Path $taskModule|Out-Null
foreach($taskRelative in (& git -C $taskUpstream ls-files)){
 $taskFrom=Join-Path $taskUpstream $taskRelative
 if(!(Test-Path -LiteralPath $taskFrom -PathType Leaf)){throw 'Complete pinned OLC checkout required'}
 if((Get-Item -LiteralPath $taskFrom).LinkType){throw 'Pinned OLC source must not contain filesystem links'}
 $taskTo=Join-Path $taskModule $taskRelative;New-Item -ItemType Directory -Path (Split-Path $taskTo) -Force|Out-Null;Copy-Item -LiteralPath $taskFrom -Destination $taskTo
}
New-Item -ItemType Directory -Path "$taskModule/cmd/mcrf-olcrtc"|Out-Null
foreach($taskName in @('config.go','private_config.go','main.go','failure.go','mcrf_test.go','underlay.go','underlay_android.go')){Copy-Item -LiteralPath "$PSScriptRoot/$taskName" -Destination "$taskModule/cmd/mcrf-olcrtc/$taskName"}
Push-Location $taskModule
try {
 & git apply --whitespace=nowarn -- "$PSScriptRoot/socks-negotiation.patch"
 if($LASTEXITCODE){throw 'Pinned OLCRTC SOCKS negotiation patch does not apply'}
 & git apply --whitespace=nowarn -- "$PSScriptRoot/jitsi-rtx-track.patch"
 if($LASTEXITCODE){throw 'Pinned OLCRTC Jitsi RTX patch does not apply'}
}finally{Pop-Location}
Copy-Item -LiteralPath "$PSScriptRoot/mcrf_socks_negotiation_test.go" -Destination "$taskModule/internal/client/mcrf_socks_negotiation_test.go"
Copy-Item -LiteralPath "$PSScriptRoot/mcrf_rtx_track_test.go" -Destination "$taskModule/internal/engine/jitsi/mcrf_rtx_track_test.go"
# Keep the fork notice, Apache license, GPL adapter notice, and upstream notices.
$taskNotice=(& git -C $taskUpstream show HEAD:NOTICE) -join "`n";if($LASTEXITCODE -or !$taskNotice){throw 'Pinned fork NOTICE unavailable'}
[IO.File]::WriteAllText("$taskModule/MCRF-UPSTREAM-NOTICE",$taskNotice+"`n",[Text.UTF8Encoding]::new($false))
$taskLicense=(& git -C $taskAdapter show HEAD:LICENSE) -join "`n";if($LASTEXITCODE -or !$taskLicense.Contains('GNU GENERAL PUBLIC LICENSE')){throw 'Pinned adapter licence unavailable'}
[IO.File]::WriteAllText("$taskModule/MCRF-ADAPTER-LICENSE",$taskLicense+"`n",[Text.UTF8Encoding]::new($false))
$taskRows=@(Get-ChildItem -LiteralPath $taskModule -Recurse -File|ForEach-Object {@{path=[IO.Path]::GetRelativePath($taskModule,$_.FullName).Replace([char]92,[char]47);sha256=(Get-FileHash -LiteralPath $_.FullName).Hash.ToLowerInvariant()}}|Sort-Object path)
[IO.File]::WriteAllText("$taskStage/SOURCE_MANIFEST.json",($taskRows|ConvertTo-Json -Depth 5),[Text.UTF8Encoding]::new($false))
$taskProof=@{state='SOURCE_PREPARED_NOT_COMPILED';module=$taskModule;repository=$taskLock.repository;commit=$taskLock.commit;license=$taskLock.license;adapterCommit=$taskLock.adapterCommit;manifestSha256=(Get-FileHash "$taskStage/SOURCE_MANIFEST.json").Hash.ToLowerInvariant();compiled=$false;executed=$false;androidIntegrated=$false;dionProviderPresent=(Test-Path "$taskModule/internal/auth/dion/dion.go")}
[IO.File]::WriteAllText("$taskStage/receipt.json",($taskProof|ConvertTo-Json -Depth 6),[Text.UTF8Encoding]::new($false));Write-Output "P3_OLCRTC_SOURCE=$taskStage"
