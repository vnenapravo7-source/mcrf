[CmdletBinding()]
param(
 [Parameter(Mandatory)][string]$Executable,
 [string[]]$Arguments=@(),
 [string]$ArtifactDirectory='',
 [ValidateRange(1,30)][double]$ReserveDGB=8,
 [ValidateRange(0.01,10)][double]$ReserveCGB=3,
 [switch]$Release210TemporaryStorage,
 [switch]$Release211TemporaryStorage
)
$ErrorActionPreference='Stop'
if($Release210TemporaryStorage -and $Release211TemporaryStorage){throw 'Choose exactly one release storage exception'}
$previous211=[Environment]::GetEnvironmentVariable('MCRF_ANDROID_RELEASE_211_TEMP_STORAGE','Process')
if($Release211TemporaryStorage){$env:MCRF_ANDROID_RELEASE_211_TEMP_STORAGE='1'}
$storageArguments=@('--reserve-d-gb',$ReserveDGB,'--reserve-c-gb',$ReserveCGB)
if($Release210TemporaryStorage){$storageArguments+='--release-210-temporary-storage'}
try {
 & python -B (Join-Path $PSScriptRoot '../storage_guard.py') @storageArguments
 if($LASTEXITCODE -ne 0){throw 'Storage preflight refused this build'}
}catch{
 [Environment]::SetEnvironmentVariable('MCRF_ANDROID_RELEASE_211_TEMP_STORAGE',$previous211,'Process')
 throw
}
$names=@('CARGO_INCREMENTAL','GOCACHE','GOTMPDIR','GRADLE_USER_HOME','GRADLE_RO_DEP_CACHE','TEMP','TMP','MCRF_ANDROID_RELEASE_210_TEMP_STORAGE')
$old=@{}
foreach($name in $names){$old[$name]=[Environment]::GetEnvironmentVariable($name,'Process')}
# The producer already snapshots final artifacts into the immutable evidence stage.
# Reuse only its explicitly supported mutable target, leaving source/receipt hashes intact.
if(@($Arguments | Where-Object { (Split-Path $_ -Leaf) -eq 'csqtt_multicall_build.py' }).Count -and
   !@($Arguments | Where-Object { $_ -eq '--target-dir' -or $_ -like '--target-dir=*' }).Count){
 $Arguments+=@('--target-dir','D:\MCRF\Builds\Android\owner-native-cache-20261120-r7\target')
}
if(!$ArtifactDirectory){
 for($i=0;$i -lt $Arguments.Count;$i++){
  if($Arguments[$i] -eq '--output' -and $i+1 -lt $Arguments.Count){$ArtifactDirectory=$Arguments[$i+1];break}
  if($Arguments[$i] -like '--output=*'){$ArtifactDirectory=$Arguments[$i].Substring(9);break}
 }
}
try{
 if($Release210TemporaryStorage){$env:MCRF_ANDROID_RELEASE_210_TEMP_STORAGE='1'}
 $env:CARGO_INCREMENTAL='0'
 $env:GOCACHE='D:\MCRF\Projects\MCRF\work\toolchains\go-build-cache'
 $env:GOTMPDIR='D:\MCRF\Projects\MCRF\work\toolchains\go-tmp'
 $env:GRADLE_USER_HOME='D:\MCRF\Projects\MCRF\work\toolchains\gradle-home'
 $env:TEMP='D:\MCRF\Temp\Android-build';$env:TMP=$env:TEMP
 if(Test-Path -LiteralPath "$env:USERPROFILE\.gradle\caches\modules-2"){$env:GRADLE_RO_DEP_CACHE="$env:USERPROFILE\.gradle\caches"}
 New-Item -ItemType Directory -Path $env:GOTMPDIR,$env:TEMP -Force|Out-Null
 & $Executable @Arguments
 if($LASTEXITCODE -ne 0){throw "Build command failed with exit code $LASTEXITCODE"}
 if($ArtifactDirectory -and (Test-Path -LiteralPath $ArtifactDirectory -PathType Container)){
  $ArtifactDirectory=[IO.Path]::GetFullPath($ArtifactDirectory)
  # Filesystem compression keeps the exact ZIP bytes already signed by the receipt.
  $compactTool='D:\MCRF\Maintenance\Compress-Closed-TextLogs-20261203.py'
  $receiptTag=[guid]::NewGuid().ToString('N')
  foreach($mode in @('--android-stored-aar-storage','--android-stored-apk-storage')){
   $compactArgs=@('-B',$compactTool,'--platform','android',$mode,'--artifact-root',$ArtifactDirectory,'--receipt-tag',$receiptTag)
   & python @compactArgs
   if($LASTEXITCODE -ne 0){throw 'Build completed, but artifact storage dry-run failed; artifacts retained'}
   & python @compactArgs --apply
   if($LASTEXITCODE -ne 0){throw 'Build completed, but artifact compression failed; inspect retained storage receipt'}
  }
 }
}finally{
 foreach($name in $names){[Environment]::SetEnvironmentVariable($name,$old[$name],'Process')}
 [Environment]::SetEnvironmentVariable('MCRF_ANDROID_RELEASE_211_TEMP_STORAGE',$previous211,'Process')
}
