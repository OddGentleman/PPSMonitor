#pragma once
static const char page[] PROGMEM=R"html(<!doctype html>
<html lang="uk"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>BLUETTI · Енергія</title>
<style>
*{box-sizing:border-box}body{margin:0;font:17px Arial,sans-serif;color:#f4f7fa;background:#0d1115}
main{max-width:860px;margin:auto;padding:6vh 5vw}header,footer,.row,.metrics{display:flex;justify-content:space-between;align-items:center}
b{letter-spacing:-.04em}header b{font-size:21px}small,footer,.muted{color:#a2afb9;font-size:15px}
#link{border:1px solid #35414a;border-radius:25px;padding:8px 12px;font-size:14px}#dot{display:inline-block;width:8px;height:8px;background:#83929e;border-radius:50%;margin-right:7px}
section{margin:4vh 0 12px;padding:6%;border:1px solid #303a42;background:#171e24;border-radius:24px}
#level{font-weight:bold;font-size:min(26vw,160px);letter-spacing:-.07em;line-height:1.25}i{font-style:normal;font-size:42%;margin-left:7px}
.track{height:26px;border-radius:6px;overflow:hidden;background:#303b43;position:relative;margin:6px 0 25px}
.track:after{content:"";position:absolute;top:0;left:0;right:0;bottom:0;background:repeating-linear-gradient(90deg,transparent 0,transparent calc(5% - 4px),#171e24 calc(5% - 4px),#171e24 5%)}
#fill{width:0;height:100%;transition:width .4s}.metrics>div{flex:1;background:#171e24;border-radius:18px;padding:4%}.metrics>div+div{margin-left:12px}
.metrics b{display:block;font-size:clamp(24px,5vw,46px);margin:12px 0 4px}footer{margin:20px 0;font-size:14px}
#alert{color:#ffbd54;margin-top:20px}#alert:empty{display:none}#time{font-size:22px}
@media(max-width:520px){header small{display:block}#link{font-size:12px}header b{font-size:18px}#time{font-size:18px}footer{font-size:12px}}
</style>
<main><header><div><b>BLUETTI</b> <small id="model"></small></div><span id="link"><span id="dot"></span><span id="state">Пошук станції</span></span></header>
<section><div class="row"><span class="muted">Заряд батареї</span><span id="mode"></span></div>
<div id="level"><span id="soc">—</span><i>%</i></div><div class="track"><div id="fill"></div></div>
<div class="row"><span id="label" class="muted">Час роботи</span><b id="time">—</b></div><div id="alert" role="alert"></div></section>
<div class="metrics"><div><small>↙ Вхід</small><b id="input">—</b><small id="sources"></small></div>
<div><small>↗ Споживання</small><b id="output">—</b><small id="ac"></small></div></div>
<footer><span>Локальний монітор</span><span id="age">Очікування даних</span></footer></main>
<script>
function el(id){return document.getElementById(id)}
function put(id,s){el(id).textContent=s}
function watts(x){return x==null?'—':x+' Вт'}
function render(d){
 var ok=d&&d.connected&&!d.stale&&d.battery!=null, n=ok?d.battery:null;
 if(d&&d.model)put('model',d.model);
 var color=!ok?'#85949e':n>50?'#69e5ac':n>=20?'#ffca62':'#ff7672';
 put('state',!d?'ESP32 недоступна':ok?'На зв’язку':d.key_exchange_failed?'Помилка шифрування':!d.connected?'Немає зв’язку зі станцією':d.last_update_seconds==null?'Очікування':'Дані застаріли');
 el('dot').style.background=el('fill').style.background=el('level').style.color=color;
 el('fill').style.width=(n||0)+'%';put('soc',ok?String(n).replace('.',','):'—');
 put('input',watts(ok?d.input_watts:null));put('output',watts(ok?d.output_watts:null));
 put('sources',ok?'AC '+watts(d.ac_input_watts)+' · DC '+watts(d.dc_input_watts):'');
 put('ac',ok&&d.ac_enabled!=null?'Вихід AC '+(d.ac_enabled?'увімкнено':'вимкнено'):'');
 var charging=ok&&d.charging, t=ok?(charging?d.time_to_full_minutes:d.remaining_minutes):null;
 put('label',charging?'До повного заряду':'Час роботи');put('time',t>0?(t>=60?Math.floor(t/60)+' год ':'')+t%60+' хв':'—');
 put('mode',charging?'Заряджання':'');put('age',d&&d.last_update_seconds!=null?(d.last_update_seconds>=5?'Оновлено '+d.last_update_seconds+' с тому':''):'Очікування даних');
 put('alert',ok&&n<=20?(n<=5?'Критичний заряд · до 5%':n<=10?'Дуже низький заряд · до 10%':'Низький заряд · до 20%'):'');
}
var pending=null;
function poll(){
 if(document.hidden || pending)return;
 var x=new XMLHttpRequest();pending=x;
 function finish(value){if(pending===x){pending=null;render(value)}}
 try{
  x.open('GET','/status');x.timeout=2800;
  x.onload=function(){try{finish(x.status===200?JSON.parse(x.responseText):null)}catch(e){finish(null)}};
  x.onerror=x.ontimeout=x.onabort=function(){finish(null)};x.send()
 }catch(e){finish(null)}
}
function restartPoll(){
 var previous=pending;pending=null;
 if(previous)previous.abort();
 if(!document.hidden){render(null);poll()}
}
if(document.addEventListener)document.addEventListener('visibilitychange',restartPoll);
poll();setInterval(poll,1000)
</script></html>)html";
