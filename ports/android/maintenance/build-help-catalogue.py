"""Compile reviewed, public-source research into a small local Kotlin catalogue."""
from pathlib import Path
import json
import argparse

ROOT=Path(__file__).resolve().parents[1]
parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument('--research-dir',type=Path,help='Import newly reviewed research; default rebuilds committed curated evidence.')
WORK=parser.parse_args().research_dir
rows=[]
if WORK is None:
    rows=json.loads((ROOT/'coordination/android-2.0.2/helper-catalogue-evidence.json').read_text(encoding='utf-8'))['articles']
else:
    for group in ('dns','client','android'):
        rows+=json.loads((WORK/f'help-research-{group}.json').read_text(encoding='utf-8-sig'))
    for group in ('dns','client','android','transports'):
        path=WORK/f'help-research-{group}-extra.json'
        if path.exists():rows+=json.loads(path.read_text(encoding='utf-8-sig'))
by_id={row['id']:row for row in rows}
assert len(by_id)==len(rows)
for group in (() if WORK is None else ('dns','client','android')):
    path=WORK/f'help-research-{group}-phrases.json'
    if path.exists():
        for id,phrases in json.loads(path.read_text(encoding='utf-8-sig')).items():
            assert id in by_id,id
            by_id[id]['phrases']=list(dict.fromkeys(by_id[id].get('phrases',[])+phrases))
merges={
    'clientx-proxy-mode-only':'androidx-proxy-mode',
    'clientx-proxy-random-port':'androidx-proxy-random-port',
    'clientx-proxy-auth':'androidx-proxy-auth',
    'clientx-proxy-localhost-remote':'androidx-share-loopback',
    'dnsx-localhost':'androidx-share-loopback',
    'dnsx-guest-isolation':'androidx-share-guest-wifi',
    'dnsx-wifi-login':'androidx-wifi-sign-in',
    'dnsx-discovery':'dnsx-local-name',
}
for old,new in merges.items():
    if old not in by_id:continue # Already merged in curated evidence.
    target=by_id[new];other=by_id.pop(old)
    target['symptoms']+=' '+other['symptoms']
    target['sources']=sorted(set(target['sources']+other['sources']))
    target['phrases']=list(dict.fromkeys(target.get('phrases',[])+other.get('phrases',[])))

patches={
 'clientx-backup-old-password':dict(title='Старый защищённый бэкап не открывается',advice='Этот выпуск не открывает старый бэкап с паролем. В версии, где он был создан, восстановите его и экспортируйте новый бэкап без пароля. Текущие данные не очищайте и файл публично не отправляйте.'),
 'clientx-subscription-auto-disabled':dict(advice='Откройте настройки обновления подписок. Если выбран пункт «Вручную», автоматического обновления не будет. Назначьте нужный интервал и отдельно проверьте ручное обновление.'),
 'androidx-proxy-random-port':dict(page='Расширенные настройки',anchor='setting.randomPort',advice='Выключите «Менять локальный порт при каждом запуске». Затем задайте фиксированный порт, переподключите MCRF и обновите порт в другой программе.'),
 'androidx-proxy-mode':dict(page='Главная',anchor=None,advice='В режиме «Только прокси» работают только настроенные программы. Для всего телефона выберите «VPN» на главном экране и подтвердите запрос Android.'),
 'androidx-proxy-auth':dict(title='Локальный прокси MCRF просит логин',advice='Проверьте логин и пароль MCRF в подключаемой программе. Если ошибка 407 приходит от удалённого прокси провайдера, проверьте данные именно того подключения.'),
 'androidx-share-public':dict(advice='Когда раздача не нужна, выключите «Разрешить подключения других устройств». MCRF требует логин и пароль для раздачи; передавайте их только своим устройствам.'),
 'dnsx-aaaa-scope':dict(advice='Проверьте маршрут сайта. Для DNS напрямую и через VPN фильтры разные. Если сайт идёт напрямую через MCRF, откройте фильтр прямого DNS. У приложения, исключённого из VPN Android, проверьте также DNS телефона.'),
 'dnsx-local-name':dict(title='По IP устройство доступно, по имени или поиску — нет',advice='Проверьте подключение по локальному IP. Имя .local и автопоиск работают внутри вашей сети. Подключите оба устройства к основной Wi-Fi-сети и проверьте, не включена ли изоляция устройств.'),
 'androidx-anubis-only-launch':dict(anchor='anubis-group-only_vpn'),
 'androidx-anubis-route-not-tunnel':dict(anchor='anubis-group-without_vpn'),
 'androidx-anubis-system-mixed':dict(anchor='anubis-group-hide_while_vpn'),
 'androidx-network-change-stale':dict(anchor='behavior.network'),
 'androidx-wake-check':dict(anchor='behavior.wake'),
 'androidx-manual-stop-recovery':dict(anchor='behavior.recovery'),
 'androidx-recovery-toggle':dict(anchor='behavior.recovery'),
 'androidx-recents-hidden':dict(anchor='behavior.recents'),
}
for id,patch in patches.items():by_id[id].update(patch)
for row in by_id.values():
    if row['id'].startswith('clientx-backup-'):row['anchor']='backup-settings'
    assert all(isinstance(row[key],str) and row[key] for key in ('id','title','symptoms','advice','page'))
    assert len(row['advice'])<=700 and len(row['title'])<=110
    assert row['anchor'] is None or isinstance(row['anchor'],str)
    assert row['sources'] and all(url.startswith('https://') for url in row['sources'])

def literal(value):
    if value is None:return 'null'
    if isinstance(value,list):return 'listOf('+','.join(literal(item) for item in value)+')'
    return json.dumps(value,ensure_ascii=False).replace('$','\\$')
result=sorted(by_id.values(),key=lambda x:x['id'])
code=['package org.mcrf.client','','/** Generated by maintenance/build-help-catalogue.py; reviewed source map lives in coordination. */','internal object HelpCatalogueExtended {']
# Split constructors to keep each JVM method below the bytecode size limit.
chunks=[result[i:i+35] for i in range(0,len(result),35)]
code+=['    val articles='+ '+'.join(f'batch{i}()' for i in range(len(chunks)))]
for i,chunk in enumerate(chunks):
    code.append(f'    private fun batch{i}()=listOf(')
    for row in chunk:
        phrases=row.get('phrases',[])
        assert len(phrases)==len(set(phrases)) and all(isinstance(p,str) and 4<=len(p)<=220 for p in phrases)
        code.append('        HelpCatalogue.Article('+','.join(literal(row[k]) for k in ('id','title','symptoms','advice','page','anchor'))+','+literal(phrases)+'),')
    code.append('    )')
code+=['}','']
(ROOT/'app/src/main/kotlin/org/mcrf/client/HelpCatalogueExtended.kt').write_text('\n'.join(code),encoding='utf-8')
(ROOT/'coordination/android-2.0.2/helper-catalogue-evidence.json').write_text(json.dumps({'note':'Curated troubleshooting classes, not a statistical popularity ranking. Advice is a check, not an established MCRF diagnosis.','merged':merges,'articles':result},ensure_ascii=False,indent=2),encoding='utf-8')
print(f'Generated {len(result)} reviewed additional scenarios, {sum(len(r.get("phrases",[])) for r in result)} natural query phrases; merged {len(merges)} duplicates.')
