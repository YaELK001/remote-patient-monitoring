import {Stream} from './stream.mjs';
import {renderChart, elapsed} from './chart.mjs';

const $ = id => document.getElementById(id);
const fmt = n => n.toLocaleString('en-US');
const labels = {
    connecting:'Connecting', disconnected:'Disconnected', ready:'Ready', live:'Live', stale:'Stale',
    'catching-up':'Catching up', finished:'Finished', cancelled:'Cancelled', interrupted:'Interrupted',
    'integrity-error':'Data conflict', 'consistency-error':'History error', incomplete:'Incomplete'
};
const isTerminal = state => ['finished','cancelled','interrupted'].includes(state);
let session, stream, active, timer, retries = 0, overflows = 0, paused = false;
let connection = 'connecting';
let paintQueued = false;
const isOperator = () => session?.role === 'OPERATOR';
const patient = () => Number($('patient').value);
const path = () => '/api/v1/runs/' + stream.run.runId;

// A test observer can record reception and application independently of painting.
function observe(channel, item, time = Date.now()) {
    window.rpmObserve?.(channel, item, time);
}

function showError(message) {
    $('notice').textContent = message;
    $('notice').hidden = !message;
}

function stop() {
    clearTimeout(timer);
    const old = active;
    active = null;
    old?.abort.abort();
    old?.socket.close();
}

function expire() {
    stop();
    stream = null;
    document.body.replaceChildren();
    location.replace(location.href);
}

async function request(url, body, signal) {
    const options = {signal: signal ? AbortSignal.any([signal, AbortSignal.timeout(10000)]) : AbortSignal.timeout(10000)};
    if (body !== undefined) {
        options.method = 'POST';
        options.headers = {'Content-Type':'application/json', [session.csrfHeader]:session.csrfToken};
        options.body = JSON.stringify(body);
    }
    const response = await fetch(url, options);
    if (response.status === 401) expire();
    if (!response.ok) throw Object.assign(new Error('Request failed'), {status: response.status});
    return response.json();
}

function render() {
    if (!stream) return;
    const selected = patient();
    const last = stream.history(selected).at(-1);
    const state = connection || stream.status(Date.now(), selected);
    const end = isTerminal(state);
    $('patientName').textContent = 'Patient ' + String(selected).padStart(2, '0');
    $('sample').textContent = last ? (state === 'live' ? 'Sample at ' : 'Last known values at ') + elapsed(last.tick - 1) : 'Awaiting first sample';
    $('sample').title = last?.generatedAt ?? '';
    $('heart').textContent = last?.heartRateBpm ?? '—';
    $('spo2').textContent = last?.spo2Pct ?? '—';
    $('temp').textContent = last?.temperatureC.toFixed(1) ?? '—';
    if ($('status').dataset.state !== state) {
        $('status').textContent = labels[state];
        $('status').dataset.state = state;
    }
    const left = stream.committed - stream.cursor;
    const buffered = stream.pending.size;
    let details = fmt(stream.committed) + ' of ' + fmt(stream.total) + ' planned readings stored';
    if (state === 'ready') details = 'Waiting for the operator';
    if (state === 'disconnected') details = 'Reconnecting automatically…';
    if (state === 'stale') details = 'No fresh sample for at least 3 seconds';
    if (state === 'catching-up') details = fmt(left) + ' unapplied across all patients · ' + fmt(buffered) + ' buffered';
    if (paused) details = 'Recovery stopped. Retry to reload stored readings.';
    if (end && stream.total > stream.committed) details += ' · ' + fmt(stream.total-stream.committed) + ' unrecorded';
    $('details').textContent = details;
    $('applied').textContent = stream.committed ? fmt(stream.cursor)+' of '+fmt(stream.committed)+' stored readings applied' : '';
    $('progress').max = stream.committed || 1;
    $('progress').value = stream.cursor;
    $('retry').hidden = !paused;
    $('start').hidden = !isOperator() || state !== 'ready';
    $('cancel').hidden = !isOperator() || !['PREPARED','RUNNING'].includes(stream.run.state);
    $('again').hidden = !isOperator() || !end;
    renderChart(stream, selected);
}

function paint() {
    if (paintQueued) return;
    paintQueued = true;
    requestAnimationFrame(() => {
        paintQueued = false;
        render();
    });
}

function fail(reason) {
    stop();
    paused = true;
    connection = reason;
    paint();
}

function reconnect() {
    stop();
    if (++retries > 10) return fail('incomplete');
    connection = 'disconnected';
    paint();
    const delay = Math.min(4000, 500 * 2 ** (retries-1) * (1 + Math.random()/4));
    timer = setTimeout(async () => {
        try {
            await request('/api/v1/session');
            if (stream && !paused) connect();
        } catch { if (stream) reconnect(); }
    }, delay);
}

async function reconcile(link) {
    if (stream.error === 'overflow') return ++overflows > 1 ? fail('incomplete') : reconnect();
    if (stream.error) return fail(stream.error);
    paint();
    if (link.loading) return;
    link.loading = true;
    try {
        while (active === link && stream.request()) {
            const [after, through] = stream.request();
            const page = await request(path()+'/readings?after='+after+'&through='+through+'&limit=100', undefined, link.abort.signal);
            if (active !== link) return;
            const time = Date.now();
            for (const item of page.items) observe('history', item, time);
            stream.page(page);
            if (stream.error) return fail(stream.error);
            paint();
        }
        if (active !== link) return;
        retries = 0;
        if (isTerminal(stream.status(Date.now(),patient()))) {
            stop();
            render();
        }
    } catch (error) {
        if (active === link) error.status === 404 ? fail('incomplete') : reconnect();
    } finally { link.loading = false; }
}

function connect() {
    stop();
    stream.reconnect();
    const url = new URL('/ws/v1/runs/'+stream.run.runId, location.origin);
    url.protocol = location.protocol === 'https:' ? 'wss:' : 'ws:';
    const socket = new WebSocket(url);
    const link = {socket, abort:new AbortController(), last:performance.now(), ready:false};
    active = link;
    socket.onclose = () => { if (active === link) reconnect(); };
    socket.onmessage = event => {
        if (active !== link) return;
        link.last = performance.now();
        const received = Date.now();
        try {
            const message = JSON.parse(event.data);
            if (!link.ready && message.type !== 'ready') return fail('integrity-error');
            if (message.type === 'reading') {
                observe('live', message, received);
                stream.accept(message);
            } else {
                const refresh = !link.ready || message.state !== stream.run.state;
                link.ready = true;
                connection = '';
                observe(message.type, message, received);
                stream.control(message);
                if (refresh && !stream.run.startedAt && message.state !== 'PREPARED') request(path()).then(run => {
                    if (stream?.run.runId === run.runId && run.startedAt) {
                        stream.run.startedAt = run.startedAt;
                        paint();
                    }
                }).catch(() => { if (active === link) reconnect(); });
            }
            reconcile(link);
        } catch { fail('integrity-error'); }
    };
}

function openRun(run) {
    stop();
    retries = overflows = 0;
    paused = false;
    connection = 'connecting';
    stream = new Stream(run, item => observe('applied', item));
    history.replaceState(null, '', '/?run='+run.runId);
    $('setup').hidden = $('waiting').hidden = true;
    $('monitor').hidden = false;
    $('count').textContent = run.patientCount + ' simulated patient' + (run.patientCount === 1 ? '' : 's');
    $('planInfo').textContent = run.plannedTicks + ' seconds · Seed ' + run.seed;
    $('patient').replaceChildren(...Array.from({length:run.patientCount}, (_,i) => new Option(String(i+1).padStart(2,'0'),i+1)));
    render();
    connect();
}

async function action(button, suffix, body) {
    button.disabled = true;
    showError('');
    try {
        const result = await request(suffix ? path()+'/'+suffix : '/api/v1/runs', body);
        if (!suffix) openRun(result);
    } catch {
        try {
            const current = await request(suffix ? path() : '/api/v1/runs/open');
            if (!suffix) openRun(current);
            if (!suffix || current.state === stream.run.state) showError('Showing the current run. Check its state before retrying.');
        } catch { showError('Could not confirm the action. Refresh to check the run.'); }
    } finally { button.disabled = false; }
}

$('plan').onsubmit = event => {
    event.preventDefault();
    const data = Object.fromEntries([...new FormData(event.target)].map(([key,v]) => [key, Number(v)]));
    action(event.submitter,'',data);
};
$('start').onclick = () => action($('start'),'start',{});
$('cancel').onclick = () => action($('cancel'),'cancel',{});
$('retry').onclick = () => location.reload();
$('refresh').onclick = () => location.reload();
$('again').onclick = () => location.assign('/');
$('patient').onchange = render;
$('history').ontoggle = render;
$('share').onclick = async () => {
    try {
        await navigator.clipboard.writeText(location.href);
        $('share').textContent = 'Link copied';
        setTimeout(() => $('share').textContent = 'Copy run link', 2000);
    } catch { showError('Copy the run link from your address bar.'); }
};
$('logout').onclick = async () => {
    try {
        const response = await fetch('/logout',{method:'POST',headers:{[session.csrfHeader]:session.csrfToken}});
        if (!response.ok) throw new Error();
        stop();
        location.replace('/login.html');
    } catch { showError('Sign out failed. Check the connection and try again.'); }
};

async function init() {
    session = await request('/api/v1/session');
    $('role').textContent = isOperator() ? 'Operator' : 'Viewer';
    const id = new URLSearchParams(location.search).get('run');
    try {
        if (id && !/^[a-f0-9-]{36}$/i.test(id)) throw {status:404};
        openRun(await request('/api/v1/runs/'+(id || 'open')));
    } catch (error) {
        if (error.status !== 404 && error.status !== 400) throw error;
        if (id) showError('Run unavailable or expired.');
        $(isOperator() ? 'setup' : 'waiting').hidden = false;
    }
}
window.addEventListener('resize',paint);
// The browser may detect network restoration before the next retry timer.
window.addEventListener('online', () => {
    if (stream && !paused && !active && connection === 'disconnected') connect();
});
document.addEventListener('visibilitychange', () => {
    if (!document.hidden && session) request('/api/v1/session').catch(() => {});
});
window.addEventListener('pageshow', event => { if (event.persisted) location.reload(); });
setInterval(() => {
    if (active && performance.now()-active.last >= 12000) reconnect();
    if (active && !connection && stream.status(Date.now(),patient()) !== $('status').dataset.state) paint();
}, 500);
init().catch(() => showError('Unable to load RPM. Check the connection and reload.'));
