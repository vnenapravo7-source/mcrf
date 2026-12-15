param([Parameter(Mandatory)][string]$NativeStage,[Parameter(Mandatory)][string]$EmulatorSerial,
 [string]$Adb='adb')
$ErrorActionPreference='Stop'
function Hash([string]$Path){(Get-FileHash -LiteralPath $Path).Hash.ToLowerInvariant()}
function Save($Value,[string]$Path){[IO.File]::WriteAllText($Path,($Value|ConvertTo-Json -Depth 12),[Text.UTF8Encoding]::new($false))}
$taskStage=(Resolve-Path -LiteralPath $NativeStage).Path
if($taskStage.Replace([char]92,[char]47) -notmatch '/steer-[a-f0-9]{12}/native$' -or $EmulatorSerial -cnotmatch '^emulator-[0-9]+$'){throw 'Owned Steer native stage and emulator only'}
if((& $Adb -s $EmulatorSerial shell getprop ro.kernel.qemu).Trim() -cne '1' -or (& $Adb -s $EmulatorSerial shell getprop ro.product.cpu.abi).Trim() -cne 'x86_64'){throw 'Never run the source fixture on the user phone'}
$taskReceipt=Get-Content "$taskStage/receipt.json" -Raw|ConvertFrom-Json -AsHashtable
if($taskReceipt.kind -cne 'steer' -or !$taskReceipt.sourceStable -or $taskReceipt.state -cnotin @('COMPILED_STEER_FIXTURE_PENDING','STEER_FIXTURE_FAILED_RETAINED','COMPILED_STEER_FIXTURE_VERIFIED')){throw 'Exact compiled Steer fixture required'}
$taskRequired=@('ip6_packet_test','host_probe_policy_test','host_route_relay_test','host_routing_test','host_api_test','host_tcp_test','host_udp_stack_test','host_dualstack_flow_test','host_dualstack_wire_test')
$taskPassed=@($taskReceipt.cases);$taskCases=@($taskRequired|Where-Object {$_ -cnotin $taskPassed})
if(!$taskCases.Count){Write-Output 'STEER_CASES_RETAINED_NO_REPLAY';return}
$taskRemote="/data/local/tmp/mcrf-steer-tests-$([guid]::NewGuid().ToString('N'))"
if($taskRemote -cnotmatch '^/data/local/tmp/mcrf-steer-tests-[a-f0-9]{32}$'){throw 'Unsafe fixture directory'}
& $Adb -s $EmulatorSerial shell mkdir -m 700 $taskRemote;if($LASTEXITCODE){throw 'Owned fixture directory creation failed'}
$taskAttempts=@();$taskFailed=$false
foreach($taskCase in $taskCases){
 $taskRow=@($taskReceipt.fixtures|Where-Object {$_.abi -ceq 'x86_64' -and $_.file -ceq "x86_64/$taskCase"});if($taskRow.Count -ne 1 -or $taskRow[0].sha256 -cne (Hash "$taskStage/x86_64/$taskCase")){throw 'Compiled C fixture digest changed'}
 & $Adb -s $EmulatorSerial push "$taskStage/x86_64/$taskCase" "$taskRemote/$taskCase" *> "$taskStage/push-$taskCase.log";if($LASTEXITCODE){throw 'Fixture transfer failed'}
 $taskRemoteSha=@(& $Adb -s $EmulatorSerial shell toybox sha256sum "$taskRemote/$taskCase");if($LASTEXITCODE -or ($taskRemoteSha -join "`n") -notmatch "^$($taskRow[0].sha256)\s"){throw 'Android fixture bytes differ'}
 & $Adb -s $EmulatorSerial shell chmod 700 "$taskRemote/$taskCase";if($LASTEXITCODE){throw 'Fixture permission failed'}
 $taskOutput=@(& $Adb -s $EmulatorSerial shell "$taskRemote/$taskCase" 2>&1);$taskExit=$LASTEXITCODE
 $taskLog="$taskStage/$taskCase-$([guid]::NewGuid().ToString('N')).log";[IO.File]::WriteAllText($taskLog,($taskOutput -join "`n"),[Text.UTF8Encoding]::new($false))
 $taskAttempts+=@{case=$taskCase;abi='x86_64';sha256=$taskRow[0].sha256;exit=$taskExit;log=$taskLog;logSha256=Hash $taskLog}
 if($taskExit -eq 0){$taskPassed+=$taskCase}else{$taskFailed=$true}
}
$taskReceipt.cases=@($taskPassed|Sort-Object -Unique)
if(!$taskReceipt.ContainsKey('ownedAttempts')){$taskReceipt.ownedAttempts=@()};$taskReceipt.ownedAttempts+=@{remote=$taskRemote;serial=$EmulatorSerial;cases=$taskAttempts}
if($taskFailed -or @($taskRequired|Where-Object {$_ -cnotin $taskReceipt.cases}).Count){$taskReceipt.state='STEER_FIXTURE_FAILED_RETAINED';Save $taskReceipt "$taskStage/receipt.json";throw 'Retain failed fixture root and completed cases; no automatic replay'}
$taskReceipt.state='COMPILED_STEER_FIXTURE_VERIFIED';$taskReceipt.nativeExecuted=$true;$taskReceipt.executedAbi='x86_64';Save $taskReceipt "$taskStage/receipt.json"
# Exact owned files only, no recursive deletion or wildcard expansion.
foreach($taskCase in $taskCases){& $Adb -s $EmulatorSerial shell rm -- "$taskRemote/$taskCase";if($LASTEXITCODE){$taskReceipt.cleanupPending=$true;Save $taskReceipt "$taskStage/receipt.json";throw 'Fixture passed; cleanup pending, do not replay cases'}}
& $Adb -s $EmulatorSerial shell rmdir $taskRemote;if($LASTEXITCODE){$taskReceipt.cleanupPending=$true;Save $taskReceipt "$taskStage/receipt.json";throw 'Fixture passed; retain directory for cleanup-only retry'}
Write-Output 'P3_STEER_C_FIXTURES_VERIFIED_X86_ONLY'
