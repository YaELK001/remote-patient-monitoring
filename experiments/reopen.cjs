const {assert,launch,login} = require('./browser.cjs');
const {snapshot,match} = require('./sql.cjs');

(async()=>{
    const id = process.argv[2];
    assert.match(id ?? '',/^[0-9a-f-]{36}$/);
    const rows = snapshot(id);
    assert.ok(rows.length>0);
    const browser = await launch();
    try {
        const page = await login(browser,'viewer',id);
        await page.waitForSelector('#status[data-state=interrupted]',{timeout:60000});
        const applied = await page.evaluate(()=>window.events.filter(e=>e.channel==='applied').map(e=>e.item));
        assert.equal(applied.length,rows.length);
        assert.ok(rows.every((row,i)=>match(applied[i],row)));
        console.log('PASS: reauthenticated, recovered interrupted run with',rows.length,'matching readings');
    } finally { await browser.close(); }
})().catch(error=>{console.error(error);process.exitCode=1;});
