"""Permission-revocation baseline and automatic WITH_VPN lifecycle checks."""
import subprocess,json,time,sys
from pathlib import Path
BASE=['C:/Users/dieonfire/AppData/Local/Android/Sdk/platform-tools/adb.exe','-s','R5CX73QYN3D']
PKG='org.mcrf.client.usagefixture'
OUT=Path('D:/MCRF/Work/anubis-usage-20261124')
def adb(*args):
 p=subprocess.run(BASE+list(args),capture_output=True,text=True,encoding='utf-8',errors='replace',timeout=40)
 if p.returncode:raise RuntimeError('ADB command failed: '+str(args[:3]))
 return p.stdout.strip()
def cmd(action,*extra):
 adb('shell','am','start','-W','-f','0x10008000','-n',PKG+'/org.mcrf.client.AnubisUsageFixtureActivity','--es','command',action,*extra);time.sleep(.7 if action=='configure' else .2)
def metrics():
 cmd('metrics');return json.loads(adb('exec-out','run-as',PKG,'cat','files/usage-metrics.json'))
def cpu():
 pid=adb('shell','pidof',PKG).split()[0]
 v=adb('exec-out','run-as',PKG,'cat','/proc/'+pid+'/stat').rsplit(')',1)[1].split()
 return int(v[11])+int(v[12])
def wait(predicate,seconds=30):
 until=time.monotonic()+seconds
 while time.monotonic()<until:
  state=metrics()
  if predicate(state):return state
  time.sleep(.5)
 raise RuntimeError('Native state deadline exceeded')
report=json.loads((OUT/'followup-results.json').read_text(encoding='utf-8')) if '--with-only' in sys.argv else {}
def save(): (OUT/'followup-results.json').write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding='utf-8')
try:
 cmd('stop');wait(lambda m:not m['tunnel'] and not m['cleanupPending'])
 if '--with-only' not in sys.argv:
  adb('shell','appops','set',PKG,'GET_USAGE_STATS','ignore')
  started=time.monotonic();state=wait(lambda m:not m['running'],5)
  report['permissionRevoked']={'stopped':True,'observedWithinMs':round((time.monotonic()-started)*1000)};save()
  adb('shell','input','-d','0','keyevent','3');time.sleep(5)
  before=metrics();ticks=cpu();start=time.monotonic();print('BASELINE_CPU_60S',flush=True)
  time.sleep(60)
  elapsed=time.monotonic()-start;delta=cpu()-ticks;after=metrics()
  assert after['queries']==before['queries'] and not after['running']
  report['observerOffCpu']={'seconds':elapsed,'processCpuMs':delta*10,'oneCorePercent':delta/elapsed,'queries':0};save()
 adb('shell','appops','set',PKG,'GET_USAGE_STATS','allow')
 adb('shell','input','-d','0','keyevent','3')
 cmd('configure','--es','mode','WITH_VPN','--ei','interval','100')
 wait(lambda m:m['running'])
 report['withVpn']=[]
 for trial in range(3):
  adb('shell','input','-d','0','keyevent','3');time.sleep(.5)
  before=metrics();assert not before['tunnel']
  newest=max([e['eventWall'] for e in before['events']],default=0)
  adb('shell','am','start','-W','-a','android.intent.action.MAIN','-c','android.intent.category.LAUNCHER','-n','com.sec.android.app.popupcalculator/.Calculator')
  state=wait(lambda m:m['tunnel'] and 'VPN' in m['status'] and not m['cleanupPending'])
  accepted=[e for e in state['events'] if e['eventWall']>newest and e['targetRule']=='WITH_VPN' and e['completed']]
  if not accepted:
   time.sleep(.3);state=metrics();accepted=[e for e in state['events'] if e['eventWall']>newest and e['targetRule']=='WITH_VPN' and e['completed']]
  assert accepted and not accepted[0]['beforeTunnel']
  time.sleep(1)
  exitAt=time.monotonic();adb('shell','input','-d','0','keyevent','3')
  wait(lambda m:not m['tunnel'] and not m['cleanupPending'],10)
  report['withVpn'].append({'trial':trial+1,'start':accepted[0],'exitObservedWithinMs':round((time.monotonic()-exitAt)*1000)})
  save();print('WITH_VPN',trial+1,'PASS',flush=True)
 report['result']='PASS_REVOCATION_BASELINE_WITH_VPN';save()
finally:
 cmd('stop')
