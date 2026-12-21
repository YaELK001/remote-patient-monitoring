const {assert, launch, login, prepare} = require('./browser.cjs');

async function smoke(browser) {
    const operator = await login(browser, 'operator');
    const id = await prepare(operator, 2, 3);
    const dropped = [];
    const viewer = await login(browser,'viewer',id,{width:360,height:800}, page =>
        page.routeWebSocket('**/ws/v1/**', socket => {
            const server = socket.connectToServer();
            server.onMessage(raw => {
                const item = JSON.parse(raw);
                if (item.type === 'reading' && item.tick === 2) dropped.push(item.seq);
                else socket.send(raw);
            });
        }));
    await viewer.waitForSelector('#status[data-state=ready]');
    assert.equal(await viewer.isVisible('#start'),false);
    await viewer.selectOption('#patient','2');
    assert.equal(await viewer.evaluate(() => document.documentElement.scrollWidth),360);

    // Drop the second tick at the viewer boundary and hold its HTTP repair until completion.
    let release;
    const gate = new Promise(resolve => release = resolve);
    await viewer.route('**/readings?*', async route => {
        await gate;
        await route.continue();
    });
    await operator.click('#start');
    await operator.waitForSelector('#status[data-state=finished]');
    await viewer.waitForFunction(() => window.events.some(e => e.channel==='status' && e.item.state==='COMPLETED'));
    const applied = page => page.evaluate(() => window.events.filter(e => e.channel==='applied').map(e => e.item.seq));
    assert.deepEqual(await applied(viewer),[1,2]);
    assert.deepEqual(dropped,[3,4]);
    await viewer.waitForSelector('#status[data-state=catching-up]');
    release();
    await viewer.waitForSelector('#status[data-state=finished]');
    for (const page of [operator,viewer]) assert.deepEqual(await applied(page),[1,2,3,4,5,6]);
    await viewer.click('summary');
    await viewer.waitForSelector('tbody tr');
    assert.deepEqual(await viewer.locator('tbody td:nth-child(2)').allTextContents(),['6','4','2']);
    await viewer.reload();
    await viewer.waitForSelector('#status[data-state=finished]');
    assert.deepEqual(await applied(viewer),[1,2,3,4,5,6]);
    await viewer.click('#logout');
    await viewer.waitForSelector('[name=password]');
    console.log('PASS: independent sessions, delayed history, ordered recovery, mobile layout, reload, logout');
}
(async () => {
    const browser = await launch();
    try { await smoke(browser); } finally { await browser.close(); }
})().catch(error => { console.error(error); process.exitCode = 1; });
