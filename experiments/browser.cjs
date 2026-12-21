const {chromium} = require('playwright');
const assert = require('node:assert/strict');

const origin = process.env.RPM_BASE_URL || 'http://127.0.0.1:8080';
assert.equal(new URL(origin).hostname, '127.0.0.1');

function launch() {
    return chromium.launch({executablePath:process.env.RPM_CHROME, headless:true});
}

async function login(browser, username, runId, viewport = {width:1360,height:840}, setup) {
    const context = await browser.newContext({baseURL: origin, viewport});
    const page = await context.newPage();
    page.setDefaultTimeout(10000);
    page.on('pageerror', error => console.error(error.message));
    await page.addInitScript(() => {
        window.events = [];
        window.rpmObserve = (channel, item, time) => {
            window.events.push({channel,item,time,mono:performance.now()});
        };
    });
    if (setup) await setup(page);
    await page.goto(runId ? '/?run='+runId : '/');
    await page.fill('[name=username]', username);
    await page.fill('[name=password]', process.env['RPM_'+username.toUpperCase()+'_PASSWORD']);
    await page.click('button[type=submit], form button');
    await page.waitForSelector('#role:not(:empty)');
    return page;
}

async function prepare(page, patients, ticks) {
    await page.fill('[name=patientCount]', String(patients));
    await page.fill('[name=plannedTicks]', String(ticks));
    await page.click('#plan button');
    await page.waitForSelector('#status[data-state=ready]');
    return new URL(page.url()).searchParams.get('run');
}

module.exports = {assert, launch, login, prepare, origin};
