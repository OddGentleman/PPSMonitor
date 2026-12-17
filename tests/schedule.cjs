// Run from PPSMonitor after tv/prepare.py. No Internet or BLE used here.
const assert=require('node:assert/strict'),fs=require('node:fs'),path=require('node:path');
const {chromium}=require('playwright');
const source='https://be-svitlo.oe.if.ua/schedule-by-queue?queue=4.2';
// Prykarpattiaoblenergo format: one entry per published day, outage periods per queue.
const day=(date,periods)=>({eventDate:date,scheduleApprovedSince:date+' 18:00',
  queues:{'4.1':[{from:'00:00',to:'24:00'}],'4.2':periods.map(([from,to])=>({from,to}))}});
(async()=>{
  const browser=await chromium.launch({headless:true,executablePath:process.env.TV_CHROME||undefined});
  try{
    const page=await browser.newPage({viewport:{width:1280,height:720},timezoneId:'Europe/Kyiv'});
    const errors=[];page.on('pageerror',e=>errors.push(e.message));
    await page.clock.install({time:new Date('2030-12-15T18:01:00Z')});
    const today='15.12.2030',next='16.12.2030';
    const evening=[['18:30','20:30'],['10:30','11:30'],['11:00','12:30']]; // unordered and overlapping
    const sixTimes=[0,4,8,12,16,20].map(h=>[String(h).padStart(2,'0')+':00',String(h).padStart(2,'0')+':30']);
    sixTimes[0][0]='00:00';sixTimes[5][1]='00:00'; // last one is 20:00–00:00 written as midnight
    sixTimes[5][0]='22:00';
    let body=[day(today,evening)],offline=false;
    await page.route('**/*',async route=>{
      const url=route.request().url();
      if(url.startsWith('file:'))return route.continue();
      const headers={'Access-Control-Allow-Origin':'*'};
      if(url.endsWith('/status'))return route.fulfill({headers,json:{connected:true,stale:false,battery:51.7,input_watts:0,output_watts:284,remaining_minutes:351,ac_input_watts:0,dc_input_watts:0,ac_enabled:true,last_update_seconds:2}});
      if(!offline && url===source)return route.fulfill({headers,json:{current:{queue:4,subQueue:2},schedule:body}});
      return route.abort();
    });
    await page.goto(require('node:url').pathToFileURL(path.resolve('tv/app/index.html')).href);
    const text=s=>page.locator(s).textContent();
    async function waitForReady(){
      await page.waitForFunction(()=>document.getElementById('checked').textContent.includes('Перевірено'),null,{timeout:4500});
    }
    await waitForReady();
    assert.deepEqual(await page.locator('#today .periods span').allTextContents(),['10:30–12:30','18:30–20:30']);
    assert.equal(await text('#summary'),'За графіком без світла до 20:30');
    assert.equal(await page.locator('#tomorrow').isVisible(),false);
    assert.equal(await page.locator('.key').count(),0);
    assert.equal(await text('#soc'),'51,7');
    await page.waitForTimeout(550);
    for(const width of [1280,1920]){
      await page.setViewportSize({width,height:width*9/16});
      assert(await page.evaluate(()=>document.body.scrollHeight<=innerHeight && document.body.scrollWidth<=innerWidth));
      if(width===1280)await page.screenshot({path:'.pio/schedule.png'});
    }
    body=[day(today,evening),day(next,sixTimes)];
    await page.keyboard.press('Enter');await waitForReady();
    assert.equal(await page.locator('#tomorrow .periods span').count(),6);
    assert.equal(await page.locator('#tomorrow .periods span').last().textContent(),'22:00–24:00');
    assert(await page.evaluate(()=>document.body.scrollHeight<=innerHeight));
    offline=true;await page.reload();
    await page.waitForFunction(()=>document.querySelector('#checked').textContent.includes('без оновлення'),null,{timeout:4000});
    assert.equal(await text('#soc'),'51,7');
    await page.clock.fastForward(4*60*60*1000);
    await page.waitForFunction(()=>document.querySelector('#today small').textContent==='16.12',null,{timeout:4000});
    assert.equal(await page.locator('#today .periods span').count(),6);
    assert.equal(await page.locator('#tomorrow .bar').count(),0);
    offline=false;body=[day(next,[['10:00','25:00']])];
    await page.evaluate(()=>localStorage.clear());await page.reload();
    await page.waitForFunction(()=>document.querySelector('#checked').textContent.includes('Не вдалося'),null,{timeout:4000});
    assert.equal(await page.locator('#today .bar').count(),0);
    assert.equal(await text('#soc'),'51,7');
    assert.deepEqual(errors,[]);console.log('OK queue 4.2, merged intervals, dates, midnight, offline cache, invalid times, two TV sizes');
  }finally{await browser.close()}
})().catch(err=>{console.error(err);process.exitCode=1});
