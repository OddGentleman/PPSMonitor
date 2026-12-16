// Generated TV page, simulated station and schedule. No connection to a device.
const assert=require('node:assert/strict'),fs=require('node:fs'),path=require('node:path');
const {chromium}=require('playwright');
const source='https://oblenergo.cv.ua/shutdowns/';
function fixture(date,cells){
  assert.equal(cells.length,48);
  return '<div id="gsv_t"><b>'+date+'</b></div><div id="inf7">'+
    [...cells].map(c=>'<'+c+'>'+({u:'з',o:'в',s:'мз'})[c]+'</'+c+'>').join('')+'</div>';
}
(async()=>{
  const browser=await chromium.launch({headless:true,executablePath:process.env.TV_CHROME||undefined});
  try{
    const page=await browser.newPage({viewport:{width:1280,height:720},timezoneId:'Europe/Kyiv'});
    const errors=[];page.on('pageerror',e=>errors.push(e.message));
    if(process.argv.includes('--screenshots')) await page.setViewportSize({width:1920,height:1080});
    const t0=Date.parse('2030-12-15T14:35:05Z');
    await page.clock.install({time:new Date(t0-60000)});
    await page.clock.pauseAt(new Date(t0));
    const day=fixture('15.12.2030','u'.repeat(15)+'oooos'+'u'.repeat(11)+'ooooo'+'u'.repeat(12));
    const next=fixture('16.12.2030','u'.repeat(12)+'oooos'+'u'.repeat(17)+'oooooos'+'u'.repeat(7));
    const peaks=Array.from({length:1441},(_,m)=>{
      if(m>660&&m<693)return null;
      let w=0;
      if(m>=110&&m<=248 || m>=850&&m<=1011 || m>1140&&m<1230 || m>=1375){
        w=255+Math.round(37*Math.cos(.53*m)+13*Math.sin(m*2.5));
        if(m>148&&m<180||m>870&&m<927||m>1168&&m<1186||m>1403&&m<1426)w+=570;
        if(m===156||m===903||m===1218||m===1416)w+=710;
      }
      if(m===1180)w=1960;
      if(m===1440)w=270;
      return [w,m===1180?36567:2500]
    });
    let tomorrow=day,mode='history',count=0;
    await page.route('**/*',async route=>{
      const url=route.request().url();
      if(url.startsWith('file:'))return route.continue();
      const headers={'Access-Control-Allow-Origin':'*'};
      if(url.endsWith('/power-history')){
        count++;
        if(mode==='broken')return route.fulfill({headers,json:{peaks:[]}});
        if(mode==='zero')return route.fulfill({headers,json:{uptime_ms:2500,first_minute:0,peaks:[[0,1430]]}});
        return route.fulfill({headers,json:{uptime_ms:86405000+(count>1?500:0),first_minute:0,peaks}});
      }
      if(url.endsWith('/status'))return route.fulfill({headers,json:{connected:true,stale:false,battery:65,
        input_watts:0,output_watts:270,remaining_minutes:398,ac_input_watts:0,dc_input_watts:0,ac_enabled:true,
        last_update_seconds:0,age_ms:0,sample_id:42,uptime_ms:86405000}});
      if(url===source||url===source+'?next')return route.fulfill({headers,contentType:'text/html; charset=utf-8',body:url===source?day:tomorrow});
      return route.abort();
    });
    await page.goto(require('node:url').pathToFileURL(path.resolve('tv/app/index.html')).href);
    const text=s=>page.locator(s).textContent();
    const press=key=>page.keyboard.press(key);
    await page.locator('#today .bar').waitFor({state:'attached'});
    await page.locator('#peakPower:not(:empty)').waitFor({state:'attached',timeout:4000});
    await page.clock.runFor(500);
    await page.evaluate(()=>document.getAnimations().forEach(a=>a.finish()));
    assert.equal(await text('#windowLabel'),'24 год');
    assert.equal(await text('#peakPower'),'Пік 1960 Вт');
    assert.equal(await text('#peakTime'),'12:15:36');
    assert.equal(count,1);
    assert.match(await text('.location'),/Група 7/);
    const layout=async()=>{
      const box=await page.locator('#powerPlot').boundingBox();
      assert(box.height>95);
      assert(await page.evaluate(()=>{
        const plot=el('powerPlot'),r=plot.getBoundingClientRect();
        return plot.width===plot.clientWidth && plot.height===plot.clientHeight &&
          r.top>el('schedule').getBoundingClientRect().bottom && r.bottom<innerHeight &&
          document.body.scrollHeight<=innerHeight && document.body.scrollWidth<=innerWidth;
      }));
      return box.height;
    };
    const tall=await layout();
    await page.screenshot({path:'.pio/history-day.png'});
    tomorrow=next;
    await press('Enter');
    await page.locator('#tomorrow .bar').waitFor({state:'attached'});
    assert(await layout()<tall);
    await page.screenshot({path:'.pio/history-both.png'});
    await page.evaluate(()=>document.fonts.ready);
    for(const label of ['6 год','1 год','15 хв']){
      await press('ArrowUp');
      assert.equal(await text('#windowLabel'),label);
      assert.equal(await text('#peakTime'),'12:15:36');
      if(label==='1 год')await page.screenshot({path:'.pio/history-hour.png'});
    }
    await press('ArrowLeft');await press('ArrowLeft');
    assert.notEqual(await text('#peakTime'),'12:15:36');
    await press('ArrowRight');await press('ArrowRight');
    assert.equal(await text('#peakTime'),'12:15:36');
    for(let i=0;i<3;i++)await press('ArrowDown');
    assert.equal(await text('#windowLabel'),'24 год');
    assert.equal(await text('#tick4'),'Зараз');
    for(const width of [1280,1920]){
      await page.setViewportSize({width,height:width*9/16});
      await page.clock.runFor(250);
      await layout();
    }
    mode='broken';await press('Enter');
    await page.getByText('Історія без оновлення').waitFor({state:'attached',timeout:4000});
    assert.equal(await text('#peakPower'),'Пік 1960 Вт');
    mode='zero';await press('Enter');
    await page.getByText('Без споживання').waitFor({state:'attached',timeout:4000});
    assert.equal(await text('#peakPower'),'Пік 0 Вт');
    assert.equal(await text('#peakTime'),'');
    assert.deepEqual(errors,[]);
    console.log('PASS: 24h on open, 1-second peak, time, zoom and pan, refresh failure, reboot, zero, 720p/1080p');
  }finally{await browser.close()}
})().catch(err=>{console.error(err);process.exitCode=1});
