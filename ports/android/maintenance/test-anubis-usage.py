"""Bounded native experiment. No user credentials or main-app settings touched."""
import json,subprocess,time,statistics
from pathlib import Path
ADB='C:/Users/dieonfire/AppData/Local/Android/Sdk/platform-tools/adb.exe'
BASE=[ADB,'-s','R5CX73QYN3D']
PACKAGE='org.mcrf.client.usagefixture'
OUT=Path('D:/MCRF/Work/anubis-usage-20261124')
def adb(*args):
 p=subprocess.run(BASE+list(args),capture_output=True,text=True,encoding='utf-8',errors='replace',timeout=45)
 if p.returncode:raise RuntimeError('ADB failed: '+str(args[:3]))
 return p.stdout.strip()
def command(action,*extras):
 adb('shell','am','start','-W','-f','0x10008000','-n',PACKAGE+'/org.mcrf.client.AnubisUsageFixtureActivity','--es','command',action,*extras)
 time.sleep(.15)
def metrics():
 command('metrics')
 return json.loads(adb('exec-out','run-as',PACKAGE,'cat','files/usage-metrics.json'))
def wait_for(predicate,seconds=25):
 deadline=time.monotonic()+seconds
 while time.monotonic()<deadline:
  m=metrics()
  if predicate(m):return m
  time.sleep(.6)
 raise RuntimeError('Native state deadline exceeded')
def native_cpu():
 pid=adb('shell','pidof',PACKAGE).split()[0]
 value=adb('exec-out','run-as',PACKAGE,'cat','/proc/'+pid+'/stat').rsplit(')',1)[1].split()
 return int(value[11])+int(value[12]) # utime+stime, kernel USER_HZ=100 on this Android device.
def summary(values):
 s=sorted(values)
 return {'n':len(s),'min':s[0],'median':statistics.median(s),'max':s[-1]}
report={'scope':'Isolated local SOCKS control profile. Real Android TUN lifecycle, not a provider traffic/speed test.',
        'normalIconFirstTrial':{'eventDelayMs':107,'totalMs':330},'trials':[],'cpu':[]}
def save():
 (OUT/'native-results.json').write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding='utf-8')
try:
 for interval in [100,250,500]:
  adb('shell','input','-d','0','keyevent','3')
  command('configure','--ei','interval',str(interval))
  for trial in range(8):
   adb('shell','input','-d','0','keyevent','3');time.sleep(.3)
   before=metrics(); last_event=max([e['eventWall'] for e in before['events']],default=0)
   command('start')
   connected=wait_for(lambda m:m['tunnel'] and 'VPN' in m['status'] and not m['cleanupPending'])
   adb('shell','am','start','-W','-a','android.intent.action.MAIN','-c','android.intent.category.LAUNCHER',
       '-n','com.sec.android.app.popupcalculator/.Calculator')
   time.sleep(.7)
   def relevant(m):return [e for e in m['events'] if e['eventWall']>last_event and e['beforeTunnel'] and e['completed']]
   result=wait_for(lambda m:bool(relevant(m)) and not m['tunnel'] and not m['cleanupPending'],12)
   event=relevant(result)[0]
   assert event['beforeTunnel'] and event['completed'] and event['targetRule']=='WITHOUT_VPN',event
   report['trials'].append({'intervalMs':interval,'trial':trial+1,**event})
   save();print('TRIAL',interval,trial+1,'detected',event['eventDelayMs'],'total',event['totalMs'],flush=True)
  # Screen on, stationary launcher, no VPN/native-core work. Measure total process CPU as well as query thread CPU.
  adb('shell','input','-d','0','keyevent','3');time.sleep(2)
  before=metrics();ticks=native_cpu();start=time.monotonic()
  print('CPU_WINDOW',interval,'60s',flush=True)
  time.sleep(60)
  elapsed=time.monotonic()-start;delta_ticks=native_cpu()-ticks;after=metrics()
  report['cpu'].append({'intervalMs':interval,'seconds':elapsed,'processCpuMs':delta_ticks*10,
    'oneCorePercent':delta_ticks/elapsed,'queries':after['queries']-before['queries'],
    'queryCpuMs':(after['queryCpuNs']-before['queryCpuNs'])/1e6,'failures':after['failures']-before['failures']})
  save()
 report['latencySummary']={str(i):{'detectionMs':summary([r['eventDelayMs'] for r in report['trials'] if r['intervalMs']==i]),
   'totalMs':summary([r['totalMs'] for r in report['trials'] if r['intervalMs']==i])} for i in [100,250,500]}
 report['result']='PASS_CONTROL_AND_CPU_WINDOWS';save();print(json.dumps(report['latencySummary']),flush=True)
finally:
 command('stop')
