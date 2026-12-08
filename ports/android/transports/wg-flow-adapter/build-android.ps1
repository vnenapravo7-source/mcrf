param([string]$Ndk='C:/Users/dieonfire/AppData/Local/Android/Sdk/ndk/27.2.12479018')
$ErrorActionPreference='Stop'
& "$PSScriptRoot/../../maintenance/Assert-HumanBatchReady.ps1" -Operation native-build

function WgFlowHash([string]$Path) { (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant() }
$taskProject=[IO.Path]::GetFullPath("$PSScriptRoot/../../../..")
$taskGo=Join-Path $taskProject 'work/toolchains/go1.26.8/go/bin/go.exe'
$taskTools="$Ndk/toolchains/llvm/prebuilt/windows-x86_64/bin"
$taskStage="D:/MCRF/Builds/Android/wg-flow-$([guid]::NewGuid().ToString('N'))"
$taskInput=@('go.mod','go.sum','adapter.go','socks.go','udp.go','cmd/wgflow/main.go')
$taskSnapshot=Join-Path $taskStage 'source'
New-Item -ItemType Directory -Path "$taskSnapshot/cmd/wgflow" | Out-Null
$taskSources=@{}
foreach($taskFile in $taskInput) {
    $taskOriginal=Get-Item -LiteralPath (Join-Path $PSScriptRoot $taskFile)
    if($taskOriginal.LinkType -or $taskOriginal.PSIsContainer) { throw 'WG flow input must be an ordinary file' }
    $taskSources[$taskFile]=WgFlowHash $taskOriginal.FullName
    Copy-Item -LiteralPath $taskOriginal.FullName -Destination (Join-Path $taskSnapshot $taskFile)
    if((WgFlowHash (Join-Path $taskSnapshot $taskFile)) -cne $taskSources[$taskFile]) { throw 'WG flow input changed during capture' }
}
$taskNames=@('GOOS','GOARCH','GOARM','CGO_ENABLED','CC','GOROOT','GOENV','GOWORK','GOFLAGS','GOTOOLCHAIN','GOPROXY','GOPATH','GOMODCACHE','GOCACHE','GOTMPDIR')
$taskOld=@{}
foreach($taskName in $taskNames) {$taskOld[$taskName]=[Environment]::GetEnvironmentVariable($taskName,'Process')}
$taskReceipt=[ordered]@{state='FAILED';capability='owned_wg_flow_adapter_v1';peerProof='owned_socks_peer_proof_v1';source=$taskSources;artifacts=@();notices=@();nativeExecuted=$false;apkBuilt=$false}
try {
    [Environment]::SetEnvironmentVariable('GOROOT',$null,'Process')
    $env:GOOS='android';$env:CGO_ENABLED='1';$env:GOENV='off';$env:GOWORK='off';$env:GOFLAGS='';$env:GOTOOLCHAIN='local';$env:GOPROXY='off'
    $env:GOPATH=Join-Path $taskProject 'work/toolchains/go-home'
    $env:GOMODCACHE=Join-Path $env:GOPATH 'pkg/mod'
    $env:GOCACHE=Join-Path $taskProject 'work/toolchains/go-build-cache'
    $env:GOTMPDIR=Join-Path $taskStage 'tmp'
    New-Item -ItemType Directory -Path $env:GOTMPDIR | Out-Null
    Push-Location $taskSnapshot
    try {
        & $taskGo mod verify
        if($LASTEXITCODE) {throw 'WG flow dependency verification failed'}
        $taskLinked=@{}
        foreach($taskAbi in @('arm64-v8a','armeabi-v7a','x86_64')) {
            [Environment]::SetEnvironmentVariable('GOARM',$null,'Process')
            switch($taskAbi) {
                'arm64-v8a' { $env:GOARCH='arm64';$taskTriple='aarch64-linux-android29';$taskMachine=183 }
                'armeabi-v7a' { $env:GOARCH='arm';$env:GOARM='7';$taskTriple='armv7a-linux-androideabi29';$taskMachine=40 }
                'x86_64' { $env:GOARCH='amd64';$taskTriple='x86_64-linux-android29';$taskMachine=62 }
            }
            $env:CC="$taskTools/clang.exe --target=$taskTriple"
            $taskFolder="$taskStage/jni/$taskAbi"
            New-Item -ItemType Directory -Path $taskFolder | Out-Null
            $taskBinary=Join-Path $taskFolder 'libwgflow.so'
            & $taskGo build -mod=readonly -trimpath -buildvcs=false -buildmode=pie '-ldflags=-s -w -checklinkname=0 -linkmode=external -extldflags=-Wl,-z,max-page-size=16384' -o $taskBinary ./cmd/wgflow *> "$taskStage/build-$taskAbi.log"
            if($LASTEXITCODE) {throw "WG flow compilation failed for $taskAbi"}
            $taskHeader=[byte[]]::new(20)
            $taskStream=[IO.File]::OpenRead($taskBinary)
            try { $taskStream.ReadExactly($taskHeader) } finally { $taskStream.Dispose() }
            if([BitConverter]::ToString($taskHeader[0..3]) -cne '7F-45-4C-46' -or $taskHeader[5] -ne 1 -or
                [BitConverter]::ToUInt16($taskHeader,16) -ne 3 -or [BitConverter]::ToUInt16($taskHeader,18) -ne $taskMachine) {throw 'WG flow ELF identity mismatch'}
            $taskSegments=@(& "$taskTools/llvm-readelf.exe" --program-headers --wide $taskBinary)
            if($LASTEXITCODE) {throw 'WG flow ELF headers unavailable'}
            $taskLoads=@($taskSegments|Where-Object {$_ -match '^\s*LOAD\s'})
            if(!$taskLoads.Count) {throw 'WG flow ELF has no LOAD segments'}
            foreach($taskLoad in $taskLoads) {
                if($taskLoad -notmatch '^\s*LOAD\s+0x([0-9a-fA-F]+)\s+0x([0-9a-fA-F]+).*\s+0x([0-9a-fA-F]+)\s*$' -or
                    [Convert]::ToUInt64($Matches[3],16) -lt 16384 -or
                    [Convert]::ToUInt64($Matches[1],16)%16384 -ne [Convert]::ToUInt64($Matches[2],16)%16384) {throw 'WG flow ELF is not 16 KiB aligned'}
            }
            $taskReceipt.artifacts+=@{abi=$taskAbi;sha256=WgFlowHash $taskBinary;bytes=(Get-Item -LiteralPath $taskBinary).Length}
            $taskBinaryModules=@(& $taskGo version -m $taskBinary)
            if($LASTEXITCODE) {throw 'WG flow linked dependency metadata unavailable'}
            foreach($taskLine in $taskBinaryModules) {
                if($taskLine -match '^\s+dep\s+(\S+)\s+(\S+)') {
                    $taskModule=$Matches[1];$taskVersion=$Matches[2]
                    if($taskLinked.ContainsKey($taskModule) -and $taskLinked[$taskModule] -cne $taskVersion){
                        throw "WG flow linked different versions of $taskModule across ABIs"
                    }
                    $taskLinked[$taskModule]=$taskVersion
                }
            }
        }
        if(!$taskLinked.ContainsKey('gvisor.dev/gvisor')) {throw 'WG flow stack is missing from native dependency metadata'}
        $taskNoticeDir="$taskStage/assets/licenses/wg-flow"
        New-Item -ItemType Directory -Path $taskNoticeDir | Out-Null
        $taskLinkedInputs=@($taskLinked.Keys | Sort-Object | ForEach-Object {"$_@$($taskLinked[$_])"})
        $taskModules=@(& $taskGo list -mod=readonly -m -f '{{.Path}}|{{.Dir}}' @taskLinkedInputs)
        if($LASTEXITCODE -or $taskModules.Count -ne $taskLinkedInputs.Count) {throw 'WG flow legal inputs unavailable'}
        $taskNotices=@{'Go'=Join-Path (Split-Path (Split-Path $taskGo)) 'LICENSE'}
        foreach($taskLine in $taskModules | Where-Object {$_}) {
            $taskParts=$taskLine -split '\|',2
            if($taskParts.Count -ne 2 -or !$taskLinked.ContainsKey($taskParts[0])) {continue}
            if(!$taskParts[1]) {throw 'WG flow dependency source missing'}
            $taskOrigin=[IO.Path]::GetFullPath($taskParts[1])
            if(!$taskOrigin.StartsWith([IO.Path]::GetFullPath($env:GOMODCACHE)+[IO.Path]::DirectorySeparatorChar,[StringComparison]::OrdinalIgnoreCase)) {throw 'WG flow dependency escaped the pinned cache'}
            $taskLegal=@(Get-ChildItem -LiteralPath $taskOrigin -File | Where-Object {$_.Name -match '^(LICENSE|LICENCE|COPYING|NOTICE)([._-].*)?$'})
            if(!$taskLegal.Count) {throw 'WG flow dependency license missing'}
            foreach($taskLicense in $taskLegal) {$taskNotices[$taskParts[0].Replace('/','_')+'-'+$taskLicense.Name]=$taskLicense.FullName}
        }
        foreach($taskName in ($taskNotices.Keys|Sort-Object)) {
            $taskLicense=Get-Item -LiteralPath $taskNotices[$taskName]
            if($taskLicense.LinkType -or $taskLicense.Length -lt 1 -or $taskLicense.Length -gt 2097152) {throw 'Unexpected WG flow license file'}
            $taskDestination=Join-Path $taskNoticeDir $taskName
            Copy-Item -LiteralPath $taskLicense.FullName -Destination $taskDestination
            $taskReceipt.notices+=@{name=$taskName;sha256=WgFlowHash $taskDestination;bytes=$taskLicense.Length}
        }
    } finally {Pop-Location}
    foreach($taskFile in $taskInput) {
        if((WgFlowHash (Join-Path $PSScriptRoot $taskFile)) -cne $taskSources[$taskFile] -or
            (WgFlowHash (Join-Path $taskSnapshot $taskFile)) -cne $taskSources[$taskFile]) {throw 'WG flow inputs changed during compilation'}
    }
    $taskReceipt.state='COMPILED_NOT_EXECUTED'
} finally {
    foreach($taskName in $taskNames) {[Environment]::SetEnvironmentVariable($taskName,$taskOld[$taskName],'Process')}
    [IO.File]::WriteAllText((Join-Path $taskStage 'receipt.json'),($taskReceipt|ConvertTo-Json -Depth 6),[Text.UTF8Encoding]::new($false))
    Write-Output "WG_FLOW_ANDROID=$taskStage"
}
