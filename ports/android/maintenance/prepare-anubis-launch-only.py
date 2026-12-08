"""Generate an isolated launch-only experiment; never edit production sources."""
from pathlib import Path
import json
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
OUT = Path('D:/MCRF/Work/anubis-launch-only-20261124')
HOST = 'org.mcrf.client.launchonly'
MODULE = 'org.mcrf.anubis.launchonly'
OUT.mkdir(parents=True, exist_ok=True)
sources = OUT / 'kotlin'
sources.mkdir(exist_ok=True)
removed = {'ManagedAppFreezeUi.kt', 'ManagedAppFreezeAdb.kt', 'ManagedAppFreezeAdbDaemon.kt',
           'ManagedAppFreezeWorker.kt', 'AnubisLocalAdb.kt', 'AnubisAdbDiscovery.kt',
           'AnubisPairingNative.kt', 'ShizukuInstall.kt', 'AppFreezeRecoveryNotice.kt',
           'AnubisModuleInstall.kt', 'ManagedAppFreezeRoot.kt'}
for name in removed:
    stale = sources / 'org/mcrf/client' / name
    if stale.is_file():
        stale.unlink()  # Only our previously generated overlay, never a source file.
def replace(text, old, new):
    assert old in text, old[:100]
    return text.replace(old, new)

for file in (ROOT / 'app/src/main/kotlin').rglob('*.kt'):
    if file.name in removed:
        continue
    text = file.read_text(encoding='utf-8-sig')
    if file.name == 'AppLaunchGroupsUi.kt':
        start = text.index('            addView(nodes.actionRow(\n                "Способ управления приложениями"')
        end = text.index('                Mode.entries.forEach {mode->', start)
        text = text[:start] + '''            addView(LinearLayout(this@with).apply {
                orientation=LinearLayout.VERTICAL
                tag="anubis-app-rules"
''' + text[end:]
        text = replace(text, 'Mode.entries.forEach {mode->', 'Mode.entries.filter {it!=Mode.ONLY_VPN}.forEach {mode->')
        text = replace(text, 'Mode.entries.singleOrNull {id in selected(context,it)}', 'Mode.entries.filter {it!=Mode.ONLY_VPN}.singleOrNull {id in selected(context,it)}')
        text = replace(text, 'Переключает VPN при открытии выбранных приложений и замораживает их по заданным правилам.', 'Тест: только переключение VPN при запуске приложений. Без ADB, Shizuku и заморозки.')
        start = text.index('                if(!installed)addView(text(')
        end = text.index('                return@apply', start)
        text = text[:start] + text[end:]
    if file.name == 'AnubisLaunchObserver.kt':
        text = replace(text, 'const val MODULE_PACKAGE="org.mcrf.anubis"', f'const val MODULE_PACKAGE="{MODULE}"')
        text = replace(text, '"$MODULE_PACKAGE.LaunchObserver"', '"org.mcrf.anubis.LaunchObserver"')
        text = text.replace('org.mcrf.client.ANUBIS_WINDOW', HOST+'.ANUBIS_WINDOW')
    if file.name == 'MainActivity.kt':
        start = text.index('    internal fun promptForAnubisProvider(){')
        end = text.index('\n    override fun onResume()', start)
        text = text[:start] + '    internal fun promptForAnubisProvider() = Unit\n' + text[end:]
    if file.name == 'RoutingDefaultsRussianAppsUi.kt':
        text = replace(text, 'form.addView(freeze,space(8,0))', '// No freeze control in the launch-only experiment.')
    target = sources / file.relative_to(ROOT / 'app/src/main/kotlin')
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text(text, encoding='utf-8')

stub = '''package org.mcrf.client
import android.content.Context
/** Experiment-only compatibility surface. No provider, journal, shell or Binder operations. */
internal object ManagedAppFreezeUi {
 fun observe(context:Context)=Unit
 fun onTunnelChanged(context:Context)=Unit
 fun watched(context:Context)=emptySet<String>()
 fun configureAutomatic(context:Context,apps:Set<String>){check(apps.isEmpty()){"Заморозка отсутствует в тестовой сборке"}}
 fun canManage(context:Context,id:String)=false
 fun blockReason(context:Context,id:String):String?="Заморозка отсутствует в тестовой сборке"
 fun authorized()=false
 fun providerChosen(context:Context)=true
 fun providerSummary(context:Context)="Недоступно в тестовой сборке"
 fun show(activity:MainActivity){activity.toast("Тест содержит только запуск с VPN и без VPN")}
 fun resumeSetup(activity:MainActivity)=Unit
 fun waitingForAutomaticRestore(context:Context,id:String)=false
 fun selectedForFreeze(context:Context,id:String)=false
 fun isFrozen(context:Context,id:String)=false
}
internal object ShizukuInstall { const val REQUEST=-100 }
internal object AnubisModuleInstall {
 const val REQUEST=-101
 fun isExistingInstall(context:Context)=false
 fun returned()=Unit
 fun start(activity:MainActivity){activity.toast("Установите отдельный тестовый APK Anubis Launch Only")}
}
'''
(sources / 'org/mcrf/client/LaunchOnlyCompatibility.kt').write_text(stub, encoding='utf-8')

A = '{http://schemas.android.com/apk/res/android}'
ET.register_namespace('android', 'http://schemas.android.com/apk/res/android')
ET.register_namespace('tools', 'http://schemas.android.com/tools')
manifest = ET.parse(ROOT / 'app/src/main/AndroidManifest.xml')
application = manifest.getroot().find('application')
for item in list(application):
    name = item.get(A+'name', '')
    if name in ('rikka.shizuku.ShizukuProvider', '.ManagedAppFreezeAdbProvider', '.AppFreezeRecoveryReceiver'):
        application.remove(item)
for item in list(manifest.getroot()):
    if 'shizuku' in item.get(A+'name','').lower():
        manifest.getroot().remove(item)
raw = ET.tostring(manifest.getroot(), encoding='unicode').replace('org.mcrf.client.permission.ANUBIS_EVENTS',HOST+'.permission.ANUBIS_EVENTS')
raw = raw.replace('org.mcrf.anubis"', MODULE+'"')
(OUT / 'AndroidManifest.xml').write_text(raw, encoding='utf-8')

modulejava = OUT / 'modulejava/org/mcrf/anubis'
modulejava.mkdir(parents=True, exist_ok=True)
raw = (ROOT/'anubis-module/src/main/java/org/mcrf/anubis/LaunchObserver.java').read_text()
raw = replace(raw, 'private static final String CLIENT = "org.mcrf.client";', f'private static final String CLIENT = "{HOST}";')
raw = replace(raw, '.setClassName(CLIENT, CLIENT + ".AnubisWindowReceiver")', '.setClassName(CLIENT, "org.mcrf.client.AnubisWindowReceiver")')
(modulejava/'LaunchObserver.java').write_text(raw)
raw = (ROOT/'anubis-module/src/main/AndroidManifest.xml').read_text().replace('org.mcrf.client',HOST)
raw = raw.replace('android:name=".LaunchObserver"', 'android:name="org.mcrf.anubis.LaunchObserver"')
(OUT/'module-manifest.xml').write_text(raw)
resources = OUT / 'moduleres/values'
resources.mkdir(parents=True,exist_ok=True)
(resources/'strings.xml').write_text('<resources><string name="label">Anubis · Launch Only</string><string name="description">Тест двух правил запуска VPN. Только события смены окон; без чтения экрана, ADB, Shizuku и заморозки.</string></resources>',encoding='utf-8')

init = '''gradle.beforeProject { project -> project.afterEvaluate {
 def root = new File('D:/MCRF/Work/anubis-launch-only-20261124')
 if(project.path==':app') {
 def p = project
 if(p.findProperty('isolatedFirstLaunchFixture')!='true' || p.findProperty('isolatedFirstLaunchFixtureGate')!='true') throw new GradleException('Explicit isolated fixture gates required')
 p.android.buildTypes.debug.applicationIdSuffix='.launchonly'
 p.android.defaultConfig.manifestPlaceholders.debugApplicationLabel='MCRF · Launch Only'
 p.android.sourceSets.main.manifest.srcFile(new File(root,'AndroidManifest.xml'))
 p.android.sourceSets.main.kotlin.setSrcDirs([new File(root,'kotlin')])
 p.android.sourceSets.debug.kotlin.exclude('**/AnubisPairingFixtureActivity.kt')
 p.configurations.configureEach { exclude group:'dev.rikka.shizuku' }
 }
 if(project.path==':anubis-module') {
 def m=project
 m.android.defaultConfig.applicationId='org.mcrf.anubis.launchonly'
 m.android.sourceSets.main.manifest.srcFile(new File(root,'module-manifest.xml'))
 m.android.sourceSets.main.java.setSrcDirs([new File(root,'modulejava')])
 // Replace values rather than merging duplicate labels.
 m.android.sourceSets.main.res.setSrcDirs([new File(root,'moduleres')])
 }
} }
'''
xml = OUT/'moduleres/xml'
xml.mkdir(exist_ok=True)
(xml/'anubis_launch_observer.xml').write_bytes((ROOT/'anubis-module/src/main/res/xml/anubis_launch_observer.xml').read_bytes())
(OUT/'launch-only.init.gradle').write_text(init,encoding='utf-8')
(OUT/'source-receipt.json').write_text(json.dumps({'host':HOST,'module':MODULE,'excluded':sorted(removed),'productionSourcesModified':False},indent=2))
print('Prepared isolated launch-only sources:', OUT)
