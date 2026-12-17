// Exercise the generated TV page with controlled time and simulated HTTP failures.
const fs=require('fs'),vm=require('vm'),assert=require('node:assert/strict');
const html=fs.readFileSync('tv/app/index.html','utf8');
const code=html.split('<script>')[1].split('var schedule=')[0];
let now=100000, request, visibility;
const timers={}, nodes={};
const document={hidden:false, getElementById(id){return nodes[id]??={style:{}}},
  addEventListener(name,fn){if(name==='visibilitychange') visibility=fn}};
const ctx={document, Date:class extends Date { static now(){return now} },setInterval(fn,ms){timers[ms]=fn},
  XMLHttpRequest:class {open(){} send(){request=this} abort(){this.onabort()}}};
vm.runInNewContext(code,ctx);
const sample={connected:true,stale:false,battery:46.1,input_watts:0,output_watts:360,
  age_ms:0,sample_id:42,last_update_seconds:0,remaining_minutes:249,ac_enabled:true};
function receive(data,status=200){
  request.status=status;request.responseText=JSON.stringify(data);request.onload();
}
function expect(label,soc,watts){
  assert.equal(nodes.link.className,label);
  assert.equal(nodes.soc.textContent,soc);assert.equal(nodes.output.textContent,watts);
}
receive(sample);
now+=1000;timers[1000]();request.ontimeout();
expect('live','46,1','360 Вт');
now+=1000;timers[1000]();request.onerror();
now+=1000;timers[1000]();receive(null,503);
now+=1000;timers[1000]();receive(sample);
now+=999;timers[250]();expect('live','46,1','360 Вт');
now++;timers[250]();expect('delayed','46,1','360 Вт');
assert.match(nodes.state.textContent,/5 с/);assert.match(nodes.age.textContent,/5 с тому/);
now+=9999;timers[1000]();receive({connected:false,stale:true,battery:null});
expect('delayed','46,1','360 Вт');
now++;timers[250]();expect('lost','—','—');
assert.match(nodes.state.textContent,/Зв’язок втрачено/);
timers[1000]();receive(sample);expect('lost','—','—');
timers[1000]();receive({...sample,sample_id:43,output_watts:333,age_ms:4500});
expect('live','46,1','333 Вт');
now+=500;timers[250]();expect('delayed','46,1','333 Вт');
timers[1000]();receive({...sample,sample_id:44,battery:9,output_watts:221});
expect('live','9','221 Вт');assert.match(nodes.alert.textContent,/10%/);
document.hidden=true;visibility();now+=16000;document.hidden=false;visibility();
expect('lost','—','—');
receive({...sample,sample_id:1});expect('live','46,1','360 Вт');
console.log('OK TV: timeout, 503, duplicates, 4.999/5/14.999/15s, device age, recovery, battery warning and resume');
