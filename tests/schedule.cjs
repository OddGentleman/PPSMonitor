// Run from FossibotMonitor after tv/prepare.py. No Internet or BLE used here.
const assert=require('node:assert/strict'),fs=require('node:fs'),path=require('node:path');
const {chromium}=require('playwright');
const source='https://oblenergo.cv.ua/shutdowns/';
function fixture(date,cells){
  return '<div id="gsv_t"><a>01.01.2000</a><b>'+date+'</b></div><div id="gsv_a"><b>18:00</b></div>'+
    '<div id="inf70">'+'<o>в</o>'.repeat(48)+'</div><div id="inf7" data-id="7">'+
    [...cells].map(c=>'<'+c+'>'+({u:'з',o:'в',s:'мз'})[c]+'</'+c+'>').join('')+'</div>';
}
(async()=>{
  const browser=await chromium.launch({headless:true,executablePath:process.env.TV_CHROME||undefined});
  try{
    const page=await browser.newPage({viewport:{width:1280,height:720},timezoneId:'Europe/Kyiv'});
    const errors=[];page.on('pageerror',e=>errors.push(e.message));
    await page.clock.install({time:new Date('2030-12-15T18:01:00Z')});
    const day='15.12.2030',next='16.12.2030';
    const cells='s'+'u'.repeat(20)+'oooos'+'u'.repeat(11)+'oooos'+'u'.repeat(6);
    let a=fixture(day,cells),b=a,offline=false;
    await page.route('**/*',async route=>{
      const url=route.request().url();
      if(url.startsWith('file:'))return route.continue();
      const headers={'Access-Control-Allow-Origin':'*'};
      if(url.endsWith('/status'))return route.fulfill({headers,json:{connected:true,stale:false,battery:51.7,input_watts:0,output_watts:284,remaining_minutes:351,ac_input_watts:0,dc_input_watts:0,ac_enabled:true,last_update_seconds:2}});
      if(!offline && (url===source || url===source+'?next'))return route.fulfill({headers,contentType:'text/html; charset=utf-8',body:url===source?a:b});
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
    b=fixture(next,'ooooosuu'.repeat(6));
    await page.keyboard.press('Enter');await waitForReady();
    assert.equal(await page.locator('#tomorrow .periods span').count(),6);
    assert(await page.evaluate(()=>document.body.scrollHeight<=innerHeight));
    offline=true;await page.reload();
    await page.waitForFunction(()=>document.querySelector('#checked').textContent.includes('без оновлення'),null,{timeout:4000});
    assert.equal(await text('#soc'),'51,7');
    await page.clock.fastForward(4*60*60*1000);
    await page.waitForFunction(()=>document.querySelector('#today small').textContent==='16.12',null,{timeout:4000});
    assert.equal(await page.locator('#today .periods span').count(),6);
    assert.equal(await page.locator('#tomorrow .bar').count(),0);
    offline=false;a=fixture(next,'o'.repeat(47));b=a;
    await page.evaluate(()=>localStorage.clear());await page.reload();
    await page.waitForFunction(()=>document.querySelector('#checked').textContent.includes('Не вдалося'),null,{timeout:4000});
    assert.equal(await page.locator('#today .bar').count(),0);
    assert.equal(await text('#soc'),'51,7');
    assert.deepEqual(errors,[]);console.log('OK group 7, real intervals, dates, midnight, offline cache, invalid cells, two TV sizes');
  }finally{await browser.close()}
})().catch(err=>{console.error(err);process.exitCode=1});
