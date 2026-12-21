const {match} = require('./sql.cjs');

function summarize(plan, rows, events, cutoff, restored) {
    const n = plan.patientCount;
    const planned = n * plan.plannedTicks;
    const start = Date.parse(plan.startedAt);
    const sql = new Map(), live = new Map(), received = new Set(), applied = new Set();
    let mismatches = 0, duplicates = 0, repeated = 0, orderErrors = 0, high = 0;
    let recoveryMs = null, bound, clockError = false;
    const reordered = {live:0, history:0};
    for (const row of rows) {
        const i = row.seq - 1;
        if (row.runId !== plan.runId || !Number.isInteger(i) || i < 0 || i >= planned ||
            row.tick !== 1+Math.floor(i/n) || row.patientNo !== 1+i%n || sql.has(row.seq)) mismatches++;
        else sql.set(row.seq,row);
    }
    for (const {channel,item,time,mono} of events) {
        if (time > cutoff) continue;
        if (Math.abs(time-events[0].time - (mono-events[0].mono)) > 100) clockError = true;
        if (channel === 'ready' && restored && mono >= restored) bound ??= item.lastSeq;
        if (!['live','history','applied'].includes(channel)) continue;
        const id = item.seq;
        if (!sql.has(id) || !match(item,sql.get(id))) { mismatches++; continue; }
        if (channel === 'applied') {
            if (applied.has(id)) repeated++;
            if (id !== applied.size+1 || !received.has(id)) orderErrors++;
            applied.add(id);
            if (id >= bound) recoveryMs ??= Math.round(mono-restored);
            continue;
        }
        if (received.has(id)) duplicates++;
        else if (id < high) reordered[channel]++;
        high = Math.max(high,id);
        received.add(id);
        if (channel === 'live' && !live.has(id)) live.set(id,time-start-(item.tick-1)*1000);
    }
    const delays = [...live.values()].sort((a,b)=>a-b);
    clockError ||= delays.some(ms => ms < 0);
    const percentile = p => clockError ? null : delays[Math.ceil(delays.length*p)-1] ?? null;
    return {planned, committed:sql.size, live:live.size,
        onTime:clockError ? null : delays.filter(ms=>ms<=1000).length,
        replayOnly:received.size-live.size, received:received.size, applied:applied.size,
        duplicates, repeated, orderErrors, mismatches, reordered, clockError, recoveryMs,
        p50:percentile(.5),p95:percentile(.95),p99:percentile(.99),
        integrity:sql.size===planned && applied.size===planned && !mismatches && !repeated && !orderErrors};
}
module.exports = {summarize};
