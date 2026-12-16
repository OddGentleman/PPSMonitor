import tempfile,subprocess,sys,shutil,re,json
from pathlib import Path
from xml.etree import ElementTree
Path('.pio').mkdir(exist_ok=True)
with tempfile.TemporaryDirectory(dir=".pio") as folder:
    root=Path(folder)
    for part in ('tv','src'):
        shutil.copytree(part,root/part,ignore=shutil.ignore_patterns("app"))
    ip='192.0.2.42'  # TEST-NET-1
    subprocess.run([sys.executable,root/'tv/prepare.py',ip,'7'],check=True)
    app=root/'tv/app'
    conf=(app/'config.xml').read_text('utf8')
    ElementTree.fromstring(conf)
    assert 'http://'+ip+'/hub.json' in conf
    html=(app/'index.html').read_text('utf8')
    assert 'http://'+ip+'/status' in html and "10009" in html
    assert 'http://'+ip+'/power-history' in html and 'ESP_IP' not in html
    assert 'inf7' in html and 'Група 7' in html and 'SCHEDULE_GROUP' not in html
    subprocess.run(['node','--check'],input=html.split('<script>')[1].split('</script>')[0].encode(),check=True)
    parts=re.findall(r'R"\((.*?)\)"',Path('src/main.cpp').read_text('utf8'))
    feed=json.loads(parts[0]+'test'+parts[1]+ip+parts[2])
    tile=feed['sections'][0]['tiles'][0]
    assert tile['image_url']=='http://'+ip+'/tile.png'
    assert tile['subtitle']=='Знімок · OK'
    source=Path('src/main.cpp').read_text('utf8')
    for name in ('/tile.png','/icon.png'):
        assert f'web.on("{name}",HTTP_GET,serveIcon)' in source
    assert json.loads(feed['sections'][0]['tiles'][0]['action_data'])=={'view':'status'}
    print('OK TV config, JS syntax, Preview JSON URL and tile')
