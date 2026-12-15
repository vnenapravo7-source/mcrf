param([Parameter(Mandatory)][string]$NativeStage)
$ErrorActionPreference = 'Stop'
$stage = (Resolve-Path $NativeStage).Path
# Compare every packaged notice and the capabilities against the source tree.
$python = (Get-Command python,python3 -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1).Source
if (!$python) { throw 'Python 3 is required' }
& $python "$stage/../source/android-vpn/docker/check_apk.py" "$stage/module-apk-debug.apk"
if ($LASTEXITCODE) { throw 'Steer APK contents or notices differ from the prepared source' }
