"""Prepare an unsigned Samsung TV project for an ESP32 on this LAN."""
from pathlib import Path
from ipaddress import IPv4Address
from xml.etree import ElementTree
import sys,shutil,re
root=Path(__file__).resolve().parent
if len(sys.argv)!=3 or not re.fullmatch(r'[1-9][0-9]{0,2}',sys.argv[2]):
    raise SystemExit('Usage: prepare.py MONITOR_IP GROUP_NUMBER')
group=sys.argv[2]
ip=IPv4Address(sys.argv[1])
if ip.is_reserved or ip.is_multicast or not ip.is_private or ip.is_loopback or ip.is_link_local or ip.is_unspecified:
    raise SystemExit('Use the ESP32 LAN address')
dest=root/'app'
dest.mkdir(exist_ok=True)
config=(root/'config.xml.in').read_text('utf8').replace("ESP_IP",str(ip))
ElementTree.fromstring(config)
(dest/'config.xml').write_text(config,'utf8')
shutil.copy(root/'icon.png',dest/'icon.png')
html=(root.parent/'src/page.h').read_text('utf8').split('R"html(')[1].split(')html"')[0]
html=html.replace("'/status'","'http://"+str(ip)+"/status'")
def template(name):
    return (root/(name+'.in')).read_text('utf8').replace('SCHEDULE_GROUP',group)
anchor='function render(d){'
if html.count(anchor)!=1:
    raise ValueError('Missing station renderer in the base page')
html=html.replace(anchor,template('power.js').replace('ESP_IP',str(ip))+'\n'+template('reception.js')+'\nfunction drawStation(d){')
html=html.replace('</style>',template('dashboard.css')+'</style>')
html=html.replace('<span id="link">','<div class="row"><span id="link">').replace('</header>','<b id="clock"></b></div></header>')
html=html.replace('<section>', '<div id="columns"><div id="station"><section>')
html=html.replace('<footer>', '</div>'+template('schedule.html')+'</div><footer>')
html=html.replace('<span>Локальний монітор</span>','<span>OK · оновити　Назад · вийти</span><span id="graphKeys">↑ Наблизити графік</span>')
html=html.replace('</script>',template('schedule.js')+"""
document.addEventListener('keydown',function(e){
  if(e.keyCode===10009){e.preventDefault(); tizen.application.getCurrentApplication().exit()}
  if(e.keyCode===13){poll();schedule.refresh();powerHistory.refresh()}
  if(e.keyCode>=37 && e.keyCode<=40){e.preventDefault();powerHistory.navigate(e.keyCode)}
});
document.addEventListener('visibilitychange',function(){
  if(!document.hidden) schedule.refresh()
});
powerHistory.refresh();
</script>""")
(dest/'index.html').write_text(html,'utf8')
print('TV project prepared (unsigned):',dest)
