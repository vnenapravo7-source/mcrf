param([Parameter(Mandatory)][string]$PreparedSource,
 [string]$Sdk=$env:ANDROID_HOME, [string]$Ndk, [string]$Cmake, [string]$Ninja)
$ErrorActionPreference='Stop'
if(!$Sdk){$Sdk=$env:ANDROID_SDK_ROOT}
if(!$Sdk -and $env:LOCALAPPDATA){$Sdk="$env:LOCALAPPDATA/Android/Sdk"}
$exe=if($IsWindows){'.exe'}else{''}
if(!$Ndk){$Ndk="$Sdk/ndk/27.2.12479018"}
if(!$Cmake){$Cmake="$Sdk/cmake/3.22.1/bin/cmake$exe"}
if(!$Ninja){$Ninja="$Sdk/cmake/3.22.1/bin/ninja$exe"}
$readelf=(Get-Item "$Ndk/toolchains/llvm/prebuilt/*/bin/llvm-readelf$exe" | Select-Object -First 1).FullName
function Hash([string]$Path){(Get-FileHash -LiteralPath $Path).Hash.ToLowerInvariant()}
function Save($Value,[string]$Path){[IO.File]::WriteAllText($Path,($Value|ConvertTo-Json -Depth 14),[Text.UTF8Encoding]::new($false))}
$taskPreparedRoot=(Resolve-Path -LiteralPath $PreparedSource).Path.Replace([char]92,[char]47)
$taskPrepared=Get-Content "$taskPreparedRoot/receipt.json" -Raw|ConvertFrom-Json
if($taskPrepared.state -cne 'SOURCE_PREPARED_NOT_COMPILED' -or
   $taskPrepared.revision -cne '0f6b85d652f8573f3c3eacde0e709a0b8d12a154' -or
   $taskPrepared.manifestSha256 -cne (Hash "$taskPreparedRoot/SOURCE_MANIFEST.json")){throw 'Frozen Steer v2.5.0 source required'}
$taskManifest=@(Get-Content "$taskPreparedRoot/SOURCE_MANIFEST.json" -Raw|ConvertFrom-Json)
function Assert-Source{
 foreach($taskRow in $taskManifest){
  if([IO.Path]::IsPathRooted($taskRow.path) -or '..' -in ($taskRow.path -split '[/\\]')){throw 'Unsafe frozen source path'}
  $taskFile=Join-Path $taskPreparedRoot $taskRow.path
  if((Get-Item -LiteralPath $taskFile).LinkType -or (Get-Item $taskFile).Length -ne $taskRow.bytes -or (Hash $taskFile) -cne $taskRow.sha256){throw 'Frozen Steer source changed'}
 }
}
Assert-Source
$taskStage="$taskPreparedRoot/native"
$taskScratch="$taskPreparedRoot/cxx"
New-Item -ItemType Directory -Path $taskStage,$taskScratch|Out-Null
$taskReceipt=@{state='BUILDING';kind='steer';revision=$taskPrepared.revision;sourceStable=$false;
 sourceManifestSha256=$taskPrepared.manifestSha256;preparedSource=$taskPreparedRoot;artifacts=@();fixtures=@();cases=@();nativeExecuted=$false;apkBuilt=$false}
$tests=@('ip6_packet_test','host_probe_policy_test','host_route_relay_test','host_routing_test','host_api_test','host_tcp_test','host_udp_stack_test','host_dualstack_flow_test','host_dualstack_wire_test')
Save $taskReceipt "$taskStage/receipt.json"
try{
 foreach($taskAbi in @('arm64-v8a','x86_64')){
  $taskBuild="$taskScratch/$taskAbi";New-Item -ItemType Directory -Path $taskBuild|Out-Null
  $taskArgs=@('-S',"$taskPreparedRoot/source/android-vpn/core/src/main/cpp",'-B',$taskBuild,'-G','Ninja',"-DCMAKE_MAKE_PROGRAM=$Ninja","-DCMAKE_TOOLCHAIN_FILE=$Ndk/build/cmake/android.toolchain.cmake","-DANDROID_NDK=$Ndk","-DANDROID_ABI=$taskAbi",'-DANDROID_PLATFORM=android-29','-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON','-DCMAKE_BUILD_TYPE=Release','-DCMAKE_OBJECT_PATH_MAX=180','-DFETCHCONTENT_UPDATES_DISCONNECTED=ON')
  if(Test-Path "$taskPreparedRoot/inputs"){$taskArgs+="-DSTEER_ARCHIVES=$taskPreparedRoot/inputs"}
  & $Cmake @taskArgs *> "$taskStage/configure-$taskAbi.log";if($LASTEXITCODE){throw "Steer configure failed: $taskAbi"}
  $taskTargets=@('steer_vpn')+$tests
  & $Cmake --build $taskBuild --target @taskTargets --parallel 4 *> "$taskStage/build-$taskAbi.log";if($LASTEXITCODE){throw "Steer fixture compile failed: $taskAbi"}
  New-Item -ItemType Directory -Path "$taskStage/$taskAbi"|Out-Null
  $taskNames=@('libsteer_vpn.so')+$tests
  foreach($taskName in $taskNames){
   $taskFrom="$taskBuild/$taskName";$taskTo="$taskStage/$taskAbi/$taskName";Copy-Item -LiteralPath $taskFrom -Destination $taskTo
   $taskBytes=[IO.File]::ReadAllBytes($taskTo);$taskMachine=if($taskAbi -ceq 'arm64-v8a'){183}else{62}
   if([BitConverter]::ToString($taskBytes[0..5]) -cne '7F-45-4C-46-02-01' -or [BitConverter]::ToUInt16($taskBytes,18) -ne $taskMachine){throw 'Steer ELF ABI mismatch'}
   $taskProgram=@(& $readelf --program-headers --wide $taskTo);if($LASTEXITCODE){throw 'ELF segment inspection failed'}
   $taskLoads=@($taskProgram|Where-Object {$_ -match '^\s*LOAD\s'});if(!$taskLoads.Count){throw 'No ELF load segments'}
   foreach($taskLoad in $taskLoads){if($taskLoad -notmatch '^\s*LOAD\s+0x([0-9a-fA-F]+)\s+0x([0-9a-fA-F]+).*\s+0x([0-9a-fA-F]+)\s*$'){throw 'Unknown ELF segment format'};if([Convert]::ToUInt64($Matches[3],16) -lt 16384 -or [Convert]::ToUInt64($Matches[1],16)%16384 -ne [Convert]::ToUInt64($Matches[2],16)%16384){throw 'Steer native must be16KiB aligned'}}
   $taskRow=@{abi=$taskAbi;file="$taskAbi/$taskName";bytes=(Get-Item $taskTo).Length;sha256=Hash $taskTo;elfChecked=$true;nativeExecuted=$false}
   if($taskName -ceq 'libsteer_vpn.so'){$taskReceipt.artifacts+=,$taskRow}else{$taskReceipt.fixtures+=,$taskRow}
  }
 }
 Assert-Source;$taskReceipt.sourceStable=$true;$taskReceipt.state='COMPILED_STEER_FIXTURE_PENDING'
 Save $taskReceipt "$taskStage/receipt.json"
}catch{$taskReceipt.state='FAILED_NATIVE_RETAINED';Save $taskReceipt "$taskStage/receipt.json";throw}
Write-Output "P3_STEER_COMPILED_NOT_ADMITTED=$taskStage"
