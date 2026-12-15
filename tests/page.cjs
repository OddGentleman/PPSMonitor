const {readFileSync}=require('fs'), vm=require('vm'), assert=require('assert');
const page=readFileSync('src/page.h','utf8');
const fields={};
for(const [,id] of page.matchAll(/id="(\w+)"/g)) fields[id]={style:{}};
const ctx={document:{getElementById:id=>fields[id]},setInterval(){},XMLHttpRequest:class{open(){} send(){}}};
vm.runInNewContext(page.split('<script>')[1].split('</script>')[0],ctx);
for(const n of [100,51,50,20,19,10,5,0]){
  ctx.render({connected:true,stale:false,battery:n,input_watts:0,output_watts:320,remaining_minutes:498,last_update_seconds:1});
  assert.equal(fields.soc.textContent,n);
  assert.equal(fields.fill.style.background,n>50?'#69e5ac':n>=20?'#ffca62':'#ff7672');
  assert.equal(fields.time.textContent,'8 год 18 хв');
  assert.equal(!!fields.alert.textContent,n<=20);
}
for(const d of [null,{connected:false,battery:88},{connected:true,stale:true,battery:75}]){
  ctx.render(d); assert.equal(fields.soc.textContent,'—');assert.equal(fields.output.textContent,'—');
}
console.log("OK: UI thresholds, time, lost Wi-Fi, BLE, stale");
let tick,visibility;
const pending=[];
const test={
  setInterval(fn,ms){assert.equal(ms,1000);tick=fn},
  document:{getElementById:id=>fields[id],hidden:false,addEventListener(type,fn){
    assert.equal(type,'visibilitychange');visibility=fn;
  }},
  XMLHttpRequest:class{
    open(method,url){assert.equal(method,'GET');assert.equal(url,'/status')}
    send(){pending.push(this)}
    abort(){this.onabort()}
  }
};
vm.runInNewContext(page.split('<script>')[1].split('</script>')[0],test);
tick();tick();assert.equal(pending.length,1);
pending[0].ontimeout();tick();assert.equal(pending.length,2);
test.document.hidden=true;visibility();tick();assert.equal(pending.length,2);
test.document.hidden=false;visibility();assert.equal(pending.length,3);
pending[1].onerror();tick();assert.equal(pending.length,3);
pending[2].onerror();tick();assert.equal(pending.length,4);
console.log("OK: one-second interval, no overlap, timeout, visibility and late replies");
