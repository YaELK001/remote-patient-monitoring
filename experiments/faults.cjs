const {assert,launch,login,prepare} = require('./browser.cjs');

const state = (page,name,timeout=10000) => page.waitForSelector('#status[data-state="'+name+'"]',{timeout});
const applied = page => page.evaluate(()=>window.events.filter(e=>e.channel==='applied').map(e=>e.item.seq));

async function faults(browser) {
    const operator = await login(browser,'operator');
    const id = await prepare(operator,2,16);
    const viewer = setup => login(browser,'viewer',id,undefined,setup);

    // Keep the first socket silent after one tick. The second connection must recover by itself.
    let sockets = 0;
    const silent = await viewer(page=>page.routeWebSocket('**/ws/v1/**',socket=>{
        const first = ++sockets===1;
        socket.connectToServer().onMessage(raw=>{
            const item = JSON.parse(raw);
            if (!first || item.lastSeq===0 || item.seq<=2) socket.send(raw);
        });
    }));

    const offline = await viewer(page=>page.addInitScript(()=>{
        window.WebSocket = class extends WebSocket {
            constructor(...args) { super(...args); window.socket=this; }
        };
    }));
    const expiring = await viewer(page=>page.routeWebSocket('**/ws/v1/**',socket=>{
        socket.connectToServer().onMessage(raw=>{
            if (JSON.parse(raw).seq!==3) socket.send(raw);
        });
    }));
    let release;
    const gate = new Promise(resolve=>release=resolve);
    await expiring.route('**/readings?*',async route=>{
        await gate;
        await route.continue();
    });
    for (const page of [operator,silent,offline,expiring]) await state(page,'ready');
    await operator.click('#start');
    await state(offline,'live');
    await offline.context().setOffline(true);
    await offline.evaluate(()=>window.socket.close());
    await state(offline,'disconnected');
    await state(expiring,'catching-up');
    const client = expiring.context().request;
    const token = await (await client.get('/api/v1/session')).json();
    await client.post('/logout',{headers:{[token.csrfHeader]:token.csrfToken}});
    release();
    await expiring.waitForSelector('[name=password]');
    assert.equal(await expiring.locator('#monitor').count(),0);
    await state(silent,'stale');
    assert.deepEqual(await applied(silent),[1,2]);
    await state(silent,'live',15500);
    assert.ok(sockets>=2);
    await state(operator,'finished');
    await offline.context().setOffline(false);
    await state(offline,'finished');
    await state(silent,'finished');
    const expected = Array.from({length:32},(_,i)=>i+1);
    for (const page of [silent,offline,operator]) assert.deepEqual(await applied(page),expected);

    // Reopen a finished run and reload while the old request is held.
    let resume;
    const hold = new Promise(resolve=>resume=resolve);
    await offline.route('**/readings?*',async route=>{
        await hold;
        await route.continue();
    },{times:1});
    await offline.reload();
    await state(offline,'catching-up');
    await offline.reload();
    await state(offline,'finished');
    resume();
    assert.deepEqual(await applied(offline),expected);
    await operator.click('#again');
    await prepare(operator,2,3);
    await operator.click('#cancel');
    await state(operator,'cancelled');
    assert.deepEqual(await applied(operator),[]);
    console.log('PASS: stale, silence timeout, session invalidation during replay, offline completion, reload during replay and prepared cancellation');
}
(async()=>{
    const browser = await launch();
    try { await faults(browser); } finally { await browser.close(); }
})().catch(error=>{console.error(error);process.exitCode=1;});
