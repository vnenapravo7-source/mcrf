"""Read-only Windows preflight; reject a new Android build above its disk budget."""
import argparse
import json
import os
from pathlib import Path
import runpy
import sys
import struct
from contextlib import contextmanager

BASE=Path('D:/MCRF')
C_ROOTS=[Path('C:/Users/dieonfire')/p for p in ('.gradle','.android','AppData/Local/Android')]
MAINTENANCE_LOCK=BASE/'Maintenance/.android-storage-maintenance.lock'


def _lock_handle(create=False):
    import ctypes
    from ctypes import wintypes
    k=ctypes.WinDLL('kernel32',use_last_error=True)
    k.CreateFileW.argtypes=[wintypes.LPCWSTR,wintypes.DWORD,wintypes.DWORD,ctypes.c_void_p,wintypes.DWORD,wintypes.DWORD,wintypes.HANDLE]
    k.CreateFileW.restype=wintypes.HANDLE
    k.CloseHandle.argtypes=[wintypes.HANDLE]
    h=k.CreateFileW(str(MAINTENANCE_LOCK),0x80000000 | (0x40000000 if create else 0),0,None,4 if create else 3,0,None)
    if h==ctypes.c_void_p(-1).value:raise OSError(ctypes.get_last_error(),'Storage maintenance lock unavailable')
    return k,h


@contextmanager
def maintenance_lease():
    if sys.platform!='win32':yield;return
    for p in (MAINTENANCE_LOCK,*MAINTENANCE_LOCK.parents):
        if p.exists() and p.lstat().st_file_attributes&0x400:raise RuntimeError('Redirected maintenance lock')
    k,h=_lock_handle(create=True)
    try:yield
    finally:k.CloseHandle(h)


def assert_no_maintenance():
    if not MAINTENANCE_LOCK.exists():return
    try:k,h=_lock_handle()
    except OSError as e:raise RuntimeError('Storage maintenance is running; retry after it finishes') from e
    k.CloseHandle(h)


def decision(used,reserve,cap):
    if used<0 or reserve<0 or cap<=0:raise ValueError('Invalid storage budget')
    return used+reserve<=cap


def measure(paths):
    helper=BASE/'Maintenance/Measure-Mcrf-Physical.py'
    if not helper.is_file():raise RuntimeError('Required NTFS storage meter is missing: '+str(helper))
    m=runpy.run_path(str(helper))
    for i,p in enumerate(paths):
        if not p.exists():continue
        if p.is_file():
            measure_file(p,(str(i),),m)
        else:m['scan'](p,(str(i),))
    if m['errors']:raise RuntimeError('Storage scan incomplete; new build refused')
    return sum(m['sizes'][(str(i),)][1] for i in range(len(paths)))


def measure_file(path,parts,meter):
    """The toolchain scope also contains archives, which aren't directory handles."""
    if path.is_symlink():raise RuntimeError('Redirected storage input: '+str(path))
    stat=path.stat()
    if stat.st_ino in meter['seen']:return
    ct=meter['ct'];w=meter['w']
    handle=meter['open_directory']('\\\\?\\'+str(path),0x80,7,None,3,0,None)
    if handle==meter['INVALID']:raise OSError(ct.get_last_error(),'Cannot inspect storage file',str(path))
    try:
        info=ct.create_string_buffer(24)
        if not meter['directory_info'](handle,1,info,len(info)):
            raise OSError(ct.get_last_error(),'Cannot measure storage file',str(path))
        allocated,logical=struct.unpack_from('<qq',info)
        if allocated==0 and logical>=4096:
            external,provider,payload,length=w.BOOL(),w.DWORD(),ct.create_string_buffer(256),w.DWORD(256)
            status=meter['external'](str(path),ct.byref(external),ct.byref(provider),payload,ct.byref(length))
            if status<0:raise OSError(status,'Cannot inspect compressed file',str(path))
            if external.value and provider.value==2:
                high=w.DWORD();ct.set_last_error(0)
                low=meter['gcs'](str(path),ct.byref(high));error=ct.get_last_error()
                if low==0xffffffff and error:raise OSError(error,'Cannot measure compressed file',str(path))
                allocated=((low+(high.value<<32)+4095)//4096)*4096
        meter['seen'].add(stat.st_ino)
        meter['sizes'][parts][0]+=logical
        meter['sizes'][parts][1]+=allocated
        meter['sizes'][parts][2]+=1
    finally:meter['close'](handle)


def android_d_roots():
    roots=[BASE/'Builds/Android',BASE/'Builds/Tools',BASE/'Projects/MCRF/ports/android',BASE/'Tools/Android',BASE/'Tools/AndroidSdk',BASE/'Temp/Android-build']
    work=BASE/'Projects/MCRF/work'
    if work.exists():
        roots.extend(p for p in work.iterdir() if p.name.startswith('android'))
    tc=work/'toolchains'
    linux_windows={'dotnet-8.0.425','dotnet-10.0.403','linux-core-20261028','appimage-20251108','cmake-3.28.3-linux-x64','rust-1.97.1-linux-x64'}
    if tc.exists():roots.extend(p for p in tc.iterdir() if p.name not in linux_windows)
    outer=BASE/'Work'
    if outer.exists():roots.extend(p for p in outer.iterdir() if p.name.startswith(('android','native-traffic','xray','openflux')) or p.name=='Imported-D')
    return roots


def check(reserve_d=2_000_000_000,reserve_c=250_000_000,temporary_d=30_000_000_000,temporary_c=10_000_000_000,temporary_total=None):
    if sys.platform!='win32':return {'scope':'Windows drive policy does not apply on this host'}
    assert_no_maintenance()
    c=measure(C_ROOTS)
    if not decision(c,reserve_c,temporary_c):
        raise RuntimeError(f'Android C: {c/1e9:.2f} GB + {reserve_c/1e9:.2f} GB reserved exceeds temporary {temporary_c/1e9:g} GB cap. No new build. Preserve active work; clean idle generated data first.')
    d=measure(android_d_roots())
    if not decision(d,reserve_d,temporary_d):
        raise RuntimeError(f'Android D: known owned scope {d/1e9:.2f} GB + {reserve_d/1e9:.2f} GB reserved exceeds temporary {temporary_d/1e9:.2f} GB cap. No new build.')
    if temporary_total is not None and not decision(c+d,reserve_c+reserve_d,temporary_total):
        raise RuntimeError(f'Android C+D: {(c+d)/1e9:.2f} GB + {(reserve_c+reserve_d)/1e9:.2f} GB reserved exceeds temporary {temporary_total/1e9:g} GB cap. No new build.')
    # This is a conservative known scope, not an OS quota or a mid-build monitor.
    return dict(androidC=c,androidDKnown=d,reserveD=reserve_d,reserveC=reserve_c,
                permanentD=15_000_000_000,permanentC=5_000_000_000,
                temporaryD=temporary_d,temporaryC=temporary_c)


def operation_limits(release210=False):
    # Explicit user approval, 2026-12-07: one 2.1.1 build/acceptance operation.
    if os.environ.get('MCRF_ANDROID_RELEASE_211_TEMP_STORAGE')=='1':
        return (48_000_000_000,12_000_000_000,60_000_000_000)
    return (45_000_000_000,25_000_000_000,55_000_000_000) if release210 else (30_000_000_000,10_000_000_000)


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--reserve-d-gb',type=float,default=2)
    parser.add_argument('--reserve-c-gb',type=float,default=.25)
    parser.add_argument('--release-210-temporary-storage',action='store_true',
                        default=os.environ.get('MCRF_ANDROID_RELEASE_210_TEMP_STORAGE') == '1',
                        help='Use the explicitly approved Android 2.1.0 release allowance.')
    args=parser.parse_args()
    # The release allowance adds one shared 15 GB pool to the 30 GB D / 10 GB C budget.
    limits = operation_limits(args.release_210_temporary_storage)
    try:print(json.dumps(check(int(args.reserve_d_gb*1e9),int(args.reserve_c_gb*1e9),*limits)))
    except (OSError,ValueError,RuntimeError) as e:
        print('MCRF storage preflight: '+str(e),file=sys.stderr);sys.exit(2)
