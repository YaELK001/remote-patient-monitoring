const {request} = require('playwright');
const {assert,launch,login,origin} = require('./browser.cjs');
const {mkdirSync,writeFileSync} = require('node:fs');
const {join} = require('node:path');
const {setTimeout:sleep} = require('node:timers/promises');
const {snapshot} = require('./sql.cjs');
const {summarize} = require('./metrics.cjs');
const pilot = process.argv.includes('--pilot');
const until = time => sleep(Math.max(0,time-Date.now()));
const output = join(__dirname, '../target/trials',String(Date.now()));
const cases = ['A','B','C','D','E'];
mkdirSync(output,{recursive:true,mode:0o700});

async function sampleLoad(client, start, ticks) {
    let heap = 0, queue = 0, samples = 0, failures = 0;
    const metric = async name => (await (await client.get('/actuator/metrics/'+name,
        {timeout:1500})).json()).measurements;
    let first, last;
    for (let second=0;second<ticks;second+=2) {
        await until(start+second*1000+250);
        try {
            const [memory,depth,transaction] = await Promise.all([
                metric('jvm.memory.used?tag=area:heap'),metric('rpm.queue.depth'),metric('rpm.transaction')
            ]);
            heap = Math.max(heap,memory[0].value);
            queue = Math.max(queue,depth[0].value);
            last = Object.fromEntries(transaction.map(m=>[m.statistic,m.value]));
            first ??= last;
            samples++;
        } catch { failures++; }
    }
    const meanTxMs = last && last.COUNT>first.COUNT ?
        1000*(last.TOTAL_TIME-first.TOTAL_TIME)/(last.COUNT-first.COUNT) : null;
    return {heap,queue,samples,failures,meanTxMs};
}

async function operator() {
    const client = await request.newContext({baseURL:origin,failOnStatusCode:true});
    const token = await (await client.get('/api/v1/csrf')).json();
    await client.post('/login',{form:{username:'operator',password:process.env.RPM_OPERATOR_PASSWORD,
        [token.csrfParameter]:token.csrfToken}});
    const session = await (await client.get('/api/v1/session')).json();
    assert.equal(session.role,'OPERATOR');
    const headers = {[session.csrfHeader]:session.csrfToken};
    return {client,post:async (suffix,data={}) =>
        (await client.post('/api/v1/runs'+suffix,{headers,data})).json()};
}

async function trial(browser,code,rep) {
    const {client,post} = await operator();
    const plannedTicks = code==='warmup' ? 30 : pilot ? 10 : 300;
    const patientCount = code==='C' ? 100 : 10;
    const count = code==='D' ? 10 : code==='B' ? 2 : 1;
    const pages = [];
    let id, completed = false, fault, dropped = 0;
    try {
        id = (await post('',{patientCount,plannedTicks,seed:42})).runId;
        for (let i=0;i<count;i++) {
            const page = await login(browser,'viewer',id,undefined,async p=>{
                if (code==='B' && i===1) await p.addInitScript(()=>{
                    window.WebSocket = class extends WebSocket {
                        constructor(...args) { super(...args); window.activeSocket=this; }
                    };
                });
                if (code==='E') await p.routeWebSocket('**/ws/v1/**',socket=>{
                    socket.connectToServer().onMessage(raw=>{
                        if (JSON.parse(raw).seq===patientCount*plannedTicks) dropped++;
                        else socket.send(raw);
                    });
                });
            });
            pages.push(page);
            await page.waitForSelector('#status[data-state=ready]');
        }
        const plan = await post('/'+id+'/start');
        const start = Date.parse(plan.startedAt);
        const cutoff = start+(plannedTicks+(pilot?3:30))*1000;
        const telemetry = ['C','D'].includes(code) ? sampleLoad(client,start,plannedTicks) : undefined;
        if (code==='B') {
            const page = pages[1];
            await until(start+(pilot?2000:120000));
            await page.context().setOffline(true);
            const lost = await page.evaluate(()=>{window.activeSocket.close(); return Date.now();});
            await until(start+(pilot?5000:135000));
            const restored = await page.evaluate(()=>({time:Date.now(),mono:performance.now()}));
            await page.context().setOffline(false);
            fault = {lostMs:lost-start, restoredMs:restored.time-start, mono:restored.mono};
        }
        // Bracket the cutoff. Only a terminal, unchanged prefix can be scored as verified.
        await until(cutoff-1500);
        const before = await (await client.get('/api/v1/runs/'+id)).json();
        const checkedAt = Date.now();
        await until(cutoff);
        const rows = snapshot(id);
        const load = await telemetry;
        const end = await (await client.get('/api/v1/runs/'+id)).json();
        completed = end.state==='COMPLETED';
        const cutoffVerified = checkedAt <= cutoff && before.state === 'COMPLETED'
            && before.lastSeq === rows.length && rows.length === end.lastSeq;
        for (const [index,page] of pages.entries()) {
            const events = await page.evaluate(()=>window.events);
            const stats = summarize(plan,rows,events,cutoff,index===1 && fault?.mono);
            const passed = completed && cutoffVerified && stats.integrity && !stats.clockError &&
                (code!=='E' || (dropped===1 && stats.replayOnly===1)) &&
                (code!=='B' || index!==1 || (stats.recoveryMs!==null && stats.replayOnly>0 && stats.recoveryMs<=5000)) &&
                (!(code==='A' || (code==='B' && index===0)) || (stats.onTime>=stats.planned*.99 && stats.p95<=500));
            writeFileSync(join(output,[rep,code,index].join('-')+'.json'),
                JSON.stringify({plan,before,checkedAt,end,events,cutoff,fault,stats}),{mode:0o600});
            const liveBytes = events.filter(e=>e.channel==='live' && e.time<=cutoff)
                .reduce((n,e)=>n+Buffer.byteLength(JSON.stringify(e.item)),0);
            console.log(JSON.stringify({code,rep,index,pilot,fault,cutoffVerified,load,liveBytes,...stats,passed}));
            if (!passed) process.exitCode = 1;
        }
    } finally {
        if (id && !completed) await post('/'+id+'/cancel').catch(()=>{});
        await client.dispose();
        await Promise.all(browser.contexts().map(c=>c.close()));
    }
}

(async()=>{
    const browser = await launch();
    try {
        console.log(JSON.stringify({browser:browser.version(),node:process.version,pilot}));
        if (!pilot) await trial(browser,'warmup',0);
        for (let rep=1;rep<=(pilot?1:3);rep++) {
            for (const code of cases) {
                try { await trial(browser,code,rep); }
                catch (error) {
                    console.error(code,rep,'failed',error.message.split('\n')[0]);
                    process.exitCode=1;
                }
            }
            cases.push(cases.shift());
        }
    } finally { await browser.close(); }
})().catch(error=>{console.error(error.message.split('\n')[0]);process.exitCode=1;});
