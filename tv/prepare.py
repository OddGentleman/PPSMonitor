"""Build the dashboard pages from the ESP32 page and the shared TV parts.

  prepare.py MONITOR_IP QUEUE   Samsung Tizen project for an ESP32 on this LAN (tv/app)
  prepare.py --android DEST     Android TV and phone pages, configured at run time by the app
"""
from pathlib import Path
from ipaddress import IPv4Address
from xml.etree import ElementTree
import sys,shutil,re
root=Path(__file__).resolve().parent

TIZEN_KEYS="""
document.addEventListener('keydown',function(e){
  if(e.keyCode===10009){e.preventDefault(); tizen.application.getCurrentApplication().exit()}
  if(e.keyCode===13){poll();schedule.refresh();powerHistory.refresh()}
  if(e.keyCode>=37 && e.keyCode<=40){e.preventDefault();powerHistory.navigate(e.keyCode)}
});"""
# Android TV sends the same D-pad codes. Back and Menu are handled by the activity.
ANDROID_TV_KEYS="""
document.addEventListener('keydown',function(e){
  if(e.keyCode===13){poll();schedule.refresh();powerHistory.refresh()}
  if(e.keyCode>=37 && e.keyCode<=40){e.preventDefault();powerHistory.navigate(e.keyCode)}
});"""
PHONE_CONTROLS="""
function zoom(code){powerHistory.navigate(code)}
function openSettings(){if(window.App)App.openSettings()}
function refreshAll(){poll();schedule.refresh();powerHistory.refresh()}"""

# Ivano-Frankivsk outage queue (Prykarpattiaoblenergo). The Samsung TV asks the utility directly;
# the Android app fetches it natively and serves the same JSON as /schedule.
TIZEN_SCHEDULE='https://be-svitlo.oe.if.ua/schedule-by-queue?queue=SCHEDULE_GROUP'
ANDROID_SCHEDULE='/schedule'
QUEUE=re.compile(r'[1-9][0-9]?\.[1-9]')

def template(name,group,origin,schedule=TIZEN_SCHEDULE):
    text=(root/(name+'.in')).read_text('utf8').replace('SCHEDULE_SOURCE',schedule)
    return text.replace('SCHEDULE_GROUP',group).replace('http://ESP_IP',origin)

def page(group,origin,css,keys,phone=False,schedule=TIZEN_SCHEDULE):
    """origin is the ESP32 base URL for Tizen, empty for Android (same-origin requests)."""
    html=(root.parent/'src/page.h').read_text('utf8').split('R"html(')[1].split(')html"')[0]
    html=html.replace("'/status'","'"+origin+"/status'")
    anchor='function render(d){'
    if html.count(anchor)!=1:
        raise ValueError('Missing station renderer in the base page')
    html=html.replace(anchor,template('power.js',group,origin)+'\n'+template('reception.js',group,origin)+'\nfunction drawStation(d){')
    html=html.replace('</style>',css+'</style>')
    html=html.replace('<span id="link">','<div class="row"><span id="link">').replace('</header>','<b id="clock"></b></div></header>')
    html=html.replace('<section>', '<div id="columns"><div id="station"><section>')
    html=html.replace('<footer>', '</div>'+template('schedule.html',group,origin,schedule)+'</div><footer>')
    if phone:
        html=html.replace('<div class="plot">','<div class="zoom"><button onclick="zoom(40)" aria-label="Зменшити">−</button>'
            '<button onclick="zoom(37)" aria-label="Раніше">‹</button><button onclick="zoom(39)" aria-label="Пізніше">›</button>'
            '<button onclick="zoom(38)" aria-label="Наблизити">+</button></div><div class="plot">')
        html=html.replace('<span>Локальний монітор</span>','<button id="refresh" onclick="refreshAll()">Оновити</button>'
            '<button id="settings" onclick="openSettings()">Налаштування</button><span id="graphKeys"></span>')
    else:
        hint='OK · оновити　Назад · вийти' if keys is TIZEN_KEYS else 'OK · оновити　Меню · налаштування'
        html=html.replace('<span>Локальний монітор</span>','<span>'+hint+'</span><span id="graphKeys">↑ Наблизити графік</span>')
    html=html.replace('</script>',template('schedule.js',group,origin,schedule)+(PHONE_CONTROLS if phone else keys)+"""
document.addEventListener('visibilitychange',function(){
  if(!document.hidden) schedule.refresh()
});
powerHistory.refresh();
</script>""")
    if phone:
        # Touch screens have no remote hints; keep the label for the graph state only.
        html=html.replace("zoom?'↑↓ Масштаб　← → Період':'↑ Наблизити графік'","zoom?'Масштаб '+labels[zoom]:''")
    return html

def tizen(ip,group):
    dest=root/'app'
    dest.mkdir(exist_ok=True)
    config=(root/'config.xml.in').read_text('utf8').replace("ESP_IP",str(ip))
    ElementTree.fromstring(config)
    (dest/'config.xml').write_text(config,'utf8')
    shutil.copy(root/'icon.png',dest/'icon.png')
    css=template('dashboard.css',group,'')
    (dest/'index.html').write_text(page(group,'http://'+str(ip),css,TIZEN_KEYS),'utf8')
    print('TV project prepared (unsigned):',dest)

def android(dest):
    # The app replaces SCHEDULE_GROUP with the configured queue when it serves the page.
    dest=Path(dest)
    dest.mkdir(parents=True,exist_ok=True)
    tv=page('SCHEDULE_GROUP','',template('dashboard.css','SCHEDULE_GROUP',''),ANDROID_TV_KEYS,schedule=ANDROID_SCHEDULE)
    phone_css=(root.parent/'android/phone.css.in').read_text('utf8')
    phone=page('SCHEDULE_GROUP','',phone_css,None,phone=True,schedule=ANDROID_SCHEDULE)
    for name,html in (('tv.html',tv),('phone.html',phone)):
        if 'ESP_IP' in html or 'tizen.' in html:
            raise ValueError('Tizen-only code in the Android page '+name)
        (dest/name).write_text(html,'utf8')
    print('Android pages prepared:',dest)

if __name__=='__main__':
    if len(sys.argv)==3 and sys.argv[1]=='--android':
        android(sys.argv[2])
    else:
        if len(sys.argv)!=3 or not QUEUE.fullmatch(sys.argv[2]):
            raise SystemExit('Usage: prepare.py MONITOR_IP QUEUE (for example 4.2) | prepare.py --android DEST')
        ip=IPv4Address(sys.argv[1])
        if ip.is_reserved or ip.is_multicast or not ip.is_private or ip.is_loopback or ip.is_link_local or ip.is_unspecified:
            raise SystemExit('Use the ESP32 LAN address')
        tizen(ip,sys.argv[2])
