const {assert,launch,login,prepare} = require('./browser.cjs');
const {mkdirSync} = require('node:fs');
const {join} = require('node:path');
const output = process.env.RPM_CAPTURES || 'target/captures';
const applied = (page, seq) => page.waitForFunction(
    n => window.events.some(e => e.channel === 'applied' && e.item.seq === n),seq,{timeout:330000});

async function run(browser) {
    mkdirSync(output,{recursive:true});
    const operator = await login(browser,'operator');
    const id = await prepare(operator,10,300);
    console.log('Prepared',id);
    let releaseReconnect, releaseFirst, releaseSecond, releaseLive;
    const reconnect = new Promise(resolve => releaseReconnect=resolve);
    const first = new Promise(resolve => releaseFirst=resolve);
    const second = new Promise(resolve => releaseSecond=resolve);
    const live = new Promise(resolve => releaseLive=resolve);
    let lost = false, holding = true;
    const viewer = await login(browser,'viewer',id,{width:1450,height:850},page =>
        page.routeWebSocket('**/ws/v1/**',async socket => {
            if (lost) await reconnect;
            const server = socket.connectToServer();
            server.onMessage(async raw => {
                const item = JSON.parse(raw);
                if (item.seq === 1200 && !lost) {
                    lost = true;
                    socket.send(raw);
                    await socket.close({code:1001});
                    return;
                }
                if ((item.seq > 1351 || item.lastSeq > 1351) && holding) await live;
                socket.send(raw);
            });
        }));
    await viewer.route('**/readings?*',async route => {
        const after = new URL(route.request().url()).searchParams.get('after');
        if (after === '1200') await first;
        if (after === '1300') await second;
        await route.continue();
    });
    for (const page of [operator,viewer]) {
        await page.waitForSelector('#status[data-state=ready]');
        await page.selectOption('#patient','3');
    }
    await operator.click('#start');
    await applied(viewer,1200);
    await applied(operator,1350);
    releaseReconnect();
    await viewer.waitForFunction(() => window.events.some(e => e.channel==='ready' && e.item.lastSeq===1350));
    await viewer.waitForSelector('#status[data-state=catching-up]');
    await viewer.locator('main').screenshot({path:join(output,'recovery.png')});
    await viewer.waitForFunction(() => window.events.some(e => e.channel==='live' && e.item.seq===1351));
    const cursor = page => page.evaluate(() => window.events.findLast(e => e.channel==='applied').item.seq);
    assert.equal(await cursor(viewer),1200);
    releaseFirst();
    await applied(viewer,1300);
    assert.equal(await cursor(viewer),1300);
    releaseSecond();
    await applied(viewer,1351);
    assert.equal(await cursor(viewer),1351);
    holding = false;
    releaseLive();
    await applied(viewer,1360);
    await viewer.click('summary');
    await viewer.waitForSelector('tbody tr');
    const seqs = await viewer.locator('tbody td:nth-child(2)').allTextContents();
    assert.equal(seqs.filter(seq => seq==='1203').length,1);
    assert.equal(seqs[0],'1353');
    await viewer.click('summary');
    await viewer.setViewportSize({width:360,height:800});
    await viewer.locator('main').screenshot({path:join(output,'mobile.png')});
    console.log('Verified gap, fixed replay bound, held live reading and Patient 03.');
    await Promise.all([applied(viewer,3000),applied(operator,3000)]);
    const expected = Array.from({length:3000},(_,i)=>i+1);
    const logs = [];
    for (const page of [operator,viewer]) {
        const log = await page.evaluate(() => window.events.filter(e => e.channel==='applied').map(e => e.item));
        assert.deepEqual(log.map(item => item.seq),expected);
        logs.push(log);
    }
    assert.deepEqual(logs[0],logs[1]);
    const {snapshot,match} = require('./sql.cjs');
    const rows = snapshot(id);
    assert.equal(rows.length,3000);
    assert.ok(rows.every((row,i) => match(logs[0][i],row)));
    console.log('PASS: 3000 matching applications per browser and SQL, no duplicates or holes.');
}
(async () => {
    const browser = await launch();
    try { await run(browser); } finally { await browser.close(); }
})().catch(error => { console.error(error); process.exitCode = 1; });
