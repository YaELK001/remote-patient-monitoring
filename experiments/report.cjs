// Build a public table from an explicit allowlist. No URLs, UUIDs or session data.
const {readFileSync} = require('node:fs');
const lines = readFileSync(process.argv[2] || 'target/study.jsonl','utf8').trim().split('\n').map(l=>JSON.parse(l));
const results = lines.filter(r=>r.code && r.code!=='warmup');
const fmt = n => Number.isFinite(n) ? String(Math.round(n*100)/100) : 'N/A';
const percent = (n,d) => d && Number.isFinite(n) ? 100*n/d : null;
const interval = values => {
    const ordered = values.filter(Number.isFinite).sort((a,b)=>a-b);
    if (!ordered.length) return 'N/A';
    const middle = Math.floor(ordered.length/2);
    const median = ordered.length%2 ? ordered[middle] : (ordered[middle-1]+ordered[middle])/2;
    return fmt(median)+' ('+fmt(ordered[0])+'–'+fmt(ordered.at(-1))+')';
};
const print = values => console.log('| '+values.join(' | ')+' |');
const table = names => { print(names); print(names.map(()=> '---')); };
const groups = {};
const counts = {A:1,B:2,C:1,D:10,E:1};
const observations = [];
const repetitions = lines[0].pilot ? 1 : 3;
let failed = 0;
for (let rep=1; rep<=repetitions; rep++) {
    for (const [code,count] of Object.entries(counts)) {
        for (let index=0;index<count;index++) {
            const key = code+(index+1);
            const matches = results.filter(r=>r.rep===rep && r.code===code && r.index===index);
            const r = matches.length===1 ? matches[0] : null;
            if (!r?.passed) failed++;
            (groups[key] ??= []).push(r);
            observations.push({rep,key,r});
        }
    }
}
console.log('# Delivery observations\n');
console.log('See the [verification report](verification.md) for environment and limitations. Observer numbers start at one. B1 is the control and B2 is disconnected. A missing or ambiguous observation counts as unverified.\n');
console.log('**'+(observations.length-failed)+' of '+observations.length+' observer checks passed.** C and D are exploratory. Their checks cover integrity and clock flags.\n');
console.log('## Median and range across repetitions\n');
table(['Observer','On time / plan (%)','Received / SQL (%)','Applied / plan (%)','Live p95 (ms)','Recovery (ms)']);
for (const [key,group] of Object.entries(groups)) {
    const data = group.filter(r=>r?.cutoffVerified);
    print([key, interval(data.map(r=>percent(r.onTime,r.planned))),interval(data.map(r=>percent(r.received,r.committed))),
        interval(data.map(r=>percent(r.applied,r.planned))),interval(data.map(r=>r.p95)),interval(data.map(r=>r.recoveryMs))]);
}
console.log('\n## Counts and latency by observer\n');
console.log('Latency is measured in milliseconds. Each live ID contributes its first valid arrival. Copies counts extra arrivals before deduplication. Repeats counts duplicate applications. An unverified cutoff means SQL was observed later.\n');
table(['Trial','Observer','Plan','SQL','Live','On time','Replay only','Received','Applied','Copies','Repeats','Mismatches','p50','p95','p99','Result']);
for (const {key,rep,r} of observations) {
    const fields = ['planned','committed','live','onTime','replayOnly','received','applied','duplicates','repeated','mismatches','p50','p95','p99'];
    print([rep,key,...fields.map(k=>fmt(r?.[k])),!r?.cutoffVerified ? 'Unverified' : r.passed?'Pass':'Fail']);
}
console.log('\n## Outage timeline\n');
table(['Trial','Offline at (ms)','Restore requested at (ms)','Ready prefix applied after restore (ms)','Replay only']);
for (const {key,rep,r} of observations.filter(o=>o.key==='B2')) {
    print([rep,...[r?.fault?.lostMs,r?.fault?.restoredMs,r?.recoveryMs,r?.replayOnly].map(fmt)]);
}
console.log('\n## Sampled load\n');
console.log('Heap and queue are sampled maxima. JSON estimates exclude framing, control messages and history. See [measurement limits](../experiments/README.md).\n');
table(['Trial','Case','Live messages/s','Live JSON bytes/s','Heap MiB','Queue','Mean SQL transaction (ms)','Samples','Sample errors']);
for (let rep=1;rep<=repetitions;rep++) {
    for (const code of ['C','D']) {
        const rows = results.filter(r=>r.rep===rep && r.code===code);
        const load = rows[0]?.load;
        const rate = field => rows.length===counts[code] ?
            rows.reduce((sum,r)=>sum+r[field],0)/(lines[0].pilot?10:300) : null;
        print([rep,code,...[rate('live'),rate('liveBytes'),load?.heap/1048576,load?.queue,
            load?.meanTxMs,load?.samples,load?.failures].map(fmt)]);
    }
}
if (failed) process.exitCode = 1;
