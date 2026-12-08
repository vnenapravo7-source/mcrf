"""Freeze a separate experiment from the already prepared launch-only snapshot."""
from pathlib import Path
import json
import xml.etree.ElementTree as ET

ROOT=Path(__file__).resolve().parents[1]
BASE=Path('D:/MCRF/Work/anubis-launch-only-20261124')
OUT=Path('D:/MCRF/Work/anubis-usage-20261124')
OUT.mkdir(parents=True,exist_ok=True)
def replace(text,old,new):
    assert old in text,old[:100]
    return text.replace(old,new)
for source in (BASE/'kotlin').rglob('*.kt'):
    text=source.read_text(encoding='utf-8')
    if source.name=='AnubisLaunchObserver.kt':
        text=replace(text,'fun refreshWatch(context: Context) = context.contentResolver.notifyChange(watchUri(context),null)',
                     'fun refreshWatch(context: Context) = Unit // UsageStats observes foreground events directly; no Accessibility provider exists here.')
        text=replace(text,'fun onVpnStopped()=clearSession()',
                     'fun onVpnStopped(){clearSession();lastRequest=null;lastRequestAt=0L}')
        start=text.index('    fun installed(context:Context):Boolean')
        text=text[:start]+'''    fun installed(context:Context)=true
    fun enabled(context:Context)=AnubisUsageObserver.permitted(context)
    fun setupComplete(activity:MainActivity)=enabled(activity)
    fun setupHint(activity:MainActivity)="Разрешите MCRF доступ к данным об использовании приложений. Accessibility не требуется."
    fun openSettings(activity:MainActivity)=AnubisUsageObserver.settings(activity)
}
'''
    if source.name=='AppLaunchGroupsUi.kt':
        text=replace(text,'ManagedAppFreezeUi.observe(activity)','AnubisUsageObserver.refresh(activity)')
        text=replace(text,'Тест: только переключение VPN при запуске приложений. Без ADB, Shizuku и заморозки.',
                     'Тест без Accessibility: обнаруживает открытие приложений через статистику использования Android. Туннель отключается после обнаружения запуска.')
        text=replace(text,'Разрешите Anubis следить за запуском приложений','Доступ к данным об использовании')
        text=replace(text,'Настроить разрешение Anubis','Настроить доступ к статистике приложений')
        text=replace(text,'MCRF отключит свой VPN перед запуском.','MCRF отключит свой VPN после обнаружения запуска.')
        text=replace(text,'MCRF подключит VPN перед запуском.','MCRF подключит VPN после обнаружения запуска.')
    if source.name=='MainActivity.kt':
        text=(ROOT/'app/src/main/kotlin/org/mcrf/client/MainActivity.kt').read_text(encoding='utf-8')
        text=replace(text,'override fun onResume() { super.onResume();','override fun onResume() { super.onResume();AnubisUsageObserver.refresh(this);\n        if(intent.getBooleanExtra("test_help",false)){intent.removeExtra("test_help");val needle=intent.getStringExtra("test_help_query").orEmpty();handler.postDelayed({if(!isFinishing&&!isDestroyed)SmartHelpUi.show(this,needle)},2000)}\n        ')
        text=replace(text,'private fun startupChoices() {','private fun startupChoices() {\n        if(packageName=="org.mcrf.client.usagefixture"&&intent.getBooleanExtra("test_no_prompts",false))return')
    target=OUT/'kotlin'/source.relative_to(BASE/'kotlin')
    target.parent.mkdir(parents=True,exist_ok=True)
    target.write_text(text,encoding='utf-8')
fixture=ROOT/'app/src/launchUsageFixture/kotlin/org/mcrf/client/AnubisUsageObserver.kt'
(OUT/'kotlin/org/mcrf/client/AnubisUsageObserver.kt').write_bytes(fixture.read_bytes())
for name in ['RoutingProblemFixes.kt','RoutingProblemsUi.kt','SmartSearch.kt','HelpCatalogue.kt','HelpCatalogueExtended.kt','SmartHelpUi.kt','HelpAdviceUi.kt','HelpSettingTarget.kt','LocalVoiceSearch.kt','SettingsSearchIndex.kt','AppearanceMotion.kt','EyeParticleButton.kt','EdgePanelAppearance.kt','ParticlePlayfield.kt','SubscriptionGrouping.kt','ServersPage.kt','Loft.kt','AdvancedDnsEditor.kt','ClientBehaviorUi.kt']:
    (OUT/'kotlin/org/mcrf/client'/name).write_bytes((ROOT/'app/src/main/kotlin/org/mcrf/client'/name).read_bytes())
A='{http://schemas.android.com/apk/res/android}'
ET.register_namespace('android','http://schemas.android.com/apk/res/android')
ET.register_namespace('tools','http://schemas.android.com/tools')
tree=ET.parse(BASE/'AndroidManifest.xml')
manifest=tree.getroot()
ET.SubElement(manifest,'uses-permission',{A+'name':'android.permission.PACKAGE_USAGE_STATS'})
ET.SubElement(manifest,'uses-permission',{A+'name':'android.permission.RECORD_AUDIO'})
queries=manifest.find('queries')
if queries is None:queries=ET.SubElement(manifest,'queries')
ET.SubElement(ET.SubElement(queries,'intent'),'action',{A+'name':'android.speech.RecognitionService'})
app=manifest.find('application')
for item in list(app):
    if item.get(A+'name') in ('.AnubisWatchProvider','.AnubisWindowReceiver'):
        app.remove(item)
service=ET.SubElement(app,'service',{A+'name':'.AnubisUsageService',A+'exported':'false',A+'foregroundServiceType':'specialUse'})
ET.SubElement(service,'property',{A+'name':'android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE',A+'value':'User enabled app foreground detection for per-app VPN switching; polling only while screen unlocked'})
ET.SubElement(app,'activity',{A+'name':'.AnubisUsageFixtureActivity',A+'exported':'true'})
tree.write(OUT/'AndroidManifest.xml',encoding='utf-8',xml_declaration=True)
raw=(BASE/'launch-only.init.gradle').read_text(encoding='utf-8')
raw=raw.replace(str(BASE).replace('\\','/'),str(OUT).replace('\\','/'))
raw=raw.replace("applicationIdSuffix='.launchonly'","applicationIdSuffix='.usagefixture'")
raw=raw.replace("'MCRF · Launch Only'","'MCRF · Usage Test'")
# The helper isn't a dependency or task of this build.
start=raw.index(" if(project.path==':anubis-module')")
raw=raw[:start]+'} }\n'
(OUT/'usage.init.gradle').write_text(raw,encoding='utf-8')
(OUT/'snapshot.json').write_text(json.dumps({'baseSnapshot':str(BASE),'sourceChanges':'Experimental only; production files unchanged','defaultIntervalMs':100,'accessibility':False,'wakeLock':False},indent=2))
print('Prepared usage-only snapshot:',OUT)
