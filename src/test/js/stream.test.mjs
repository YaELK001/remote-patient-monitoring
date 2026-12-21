import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import { Stream } from '../../main/resources/static/stream.mjs';

const fixture = JSON.parse(readFileSync(new URL('./rpm-replay-cases.json', import.meta.url), 'utf8'));
const { defaults, cases } = fixture;
const start = Date.parse(defaults.startedAt);
const tiny = cases[0];

function createStream(run = tiny, onApply) {
    return new Stream({
        runId: run.runId,
        patientCount: run.patientCount,
        plannedTicks: run.plannedTicks,
        periodMs: defaults.periodMs,
        startedAt: defaults.startedAt,
        state: 'RUNNING'
    }, onApply);
}

function reading(run, seq) {
    const tick = 1 + Math.floor((seq - 1) / run.patientCount);
    const scheduled = start + (tick - 1) * defaults.periodMs;
    return {
        ...defaults.readingFields,
        runId: run.runId,
        seq,
        tick,
        patientNo: 1 + ((seq - 1) % run.patientCount),
        generatedAt: new Date(scheduled + defaults.generatedOffsetMs).toISOString()
    };
}

function range(first, last) {
    return Array.from({ length: last - first + 1 }, (_, index) => first + index);
}

function deliver(stream, run, step) {
    switch (step.input) {
        case 'ready':
        case 'status':
            stream.control({ type: step.input, runId: run.runId, state: step.state, lastSeq: step.lastSeq });
            break;
        case 'live':
        case 'duplicateItems':
            for (const seq of range(...step.items)) stream.accept(reading(run, seq));
            break;
        case 'conflict':
            stream.accept({ ...reading(run, step.seq), ...step.override });
            break;
        case 'page':
            assert.deepEqual(stream.request(), [step.after, step.through]);
            stream.page({
                items: step.items.length ? range(...step.items).map(seq => reading(run, seq)) : [],
                through: step.through,
                nextAfter: step.nextAfter,
                hasMore: step.hasMore
            });
            break;
        default:
            assert.fail('Unexpected fixture input ' + step.input);
    }
}

function checkSnapshot(stream, run, expected) {
    const selected = stream.history(run.selectedPatient);
    const last = selected.at(-1);
    const snapshot = {
        cursor: stream.cursor,
        pending: stream.pending.size,
        selectedLastSeq: last?.seq,
        selectedHeartRateBpm: last?.heartRateBpm,
        selectedSeqs: selected.map(item => item.seq),
        unapplied: stream.committed - stream.cursor,
        uncommittedPlan: run.plannedTicks * run.patientCount - stream.committed,
        outcome: stream.status(start + 300_000, run.selectedPatient)
    };
    if (expected.request) snapshot.request = stream.request();
    if (expected.gapTicks) snapshot.gapTicks = [last.tick + 1, stream.committed / run.patientCount];
    if (expected.occurrences) {
        snapshot.occurrences = {};
        for (const seq of Object.keys(expected.occurrences)) {
            snapshot.occurrences[seq] = selected.filter(item => item.seq === Number(seq)).length;
        }
    }
    for (const [field, value] of Object.entries(expected)) {
        assert.deepEqual(snapshot[field], value, run.id + ' / ' + field);
    }
}

for (const run of cases) {
    test(run.id, () => {
        const applied = [];
        const stream = createStream(run, item => applied.push(item.seq));
        for (const seq of range(1, run.appliedThrough)) stream.accept(reading(run, seq));
        assert.equal(stream.pending.size, 0);
        for (const step of run.steps) {
            deliver(stream, run, step);
            checkSnapshot(stream, run, step.expect);
            assert.deepEqual(applied, range(1, step.expect.cursor), 'Apply the contiguous prefix exactly once');
        }
    });
}

test('duplicate future event waits once, conflicting copy fails', () => {
    const stream = createStream();
    stream.accept(reading(tiny, 2));
    stream.accept(reading(tiny, 2));
    assert.equal(stream.pending.size, 1);
    assert.equal(stream.cursor, 0);
    stream.accept({ ...reading(tiny, 2), spo2Pct: 90 });
    assert.equal(stream.status(start), 'integrity-error');
    assert.equal(stream.cursor, 0);
});

for (const invalid of [
    { patientNo: 2 }, { tick: 2 }, { runId: cases[1].runId }, { seq: 7 },
    { generatedAt: 'invalid' }, { generatedAt: '2026-01-15' }, { generatedAt: '2026-01-15T12:00:00.0012Z' },
    { spo2Pct: 101 }, { heartRateBpm: 0 }, { heartRateBpm: 32768 },
    { temperatureC: null }, { temperatureC: 36.71 }, { temperatureC: 1000 }
]) {
    test('reject invalid reading ' + JSON.stringify(invalid), () => {
        const stream = createStream();
        stream.accept({ ...reading(tiny, 1), ...invalid });
        assert.equal(stream.status(start), 'integrity-error');
        assert.equal(stream.cursor, 0);
        assert.equal(stream.pending.size, 0);
    });
}

test('a later status cannot lower the committed bound while recovery is pending', () => {
    const stream = createStream();
    stream.control({ type: 'ready', runId: tiny.runId, state: 'RUNNING', lastSeq: 4 });
    stream.control({ type: 'status', runId: tiny.runId, state: 'INTERRUPTED', lastSeq: 2 });
    assert.equal(stream.status(start), 'integrity-error');
    assert.equal(stream.committed, 4);
});

for (const state of ['INTERRUPTED', 'CANCELLED']) {
    test(state + ' rejects readings beyond the terminal bound', () => {
        const stream = createStream();
        stream.control({ type: 'ready', runId: tiny.runId, state, lastSeq: 2 });
        stream.accept(reading(tiny, 1));
        stream.accept(reading(tiny, 2));
        stream.accept(reading(tiny, 3));
        assert.equal(stream.status(start), 'integrity-error');
        assert.equal(stream.cursor, 2);
    });

    test(state + ' cannot transition back to RUNNING', () => {
        const stream = createStream();
        stream.control({ type: 'ready', runId: tiny.runId, state, lastSeq: 2 });
        stream.control({ type: 'status', runId: tiny.runId, state: 'RUNNING', lastSeq: 2 });
        assert.equal(stream.status(start), 'integrity-error');
    });
}

test('freshness depends on scheduled sample time even after a heartbeat', () => {
    const stream = createStream();
    assert.equal(stream.status(start + 2999), 'live');
    assert.equal(stream.status(start + 3000), 'stale');
    for (const seq of range(1, 4)) stream.accept(reading(tiny, seq));
    stream.control({ type: 'status', runId: tiny.runId, state: 'RUNNING', lastSeq: 4 });
    assert.equal(stream.status(start + 3999, 2), 'live');
    assert.equal(stream.status(start + 4000, 2), 'stale');
});

test('switching patients uses each sample time independently', () => {
    const stream = createStream();
    for (const seq of range(1, 3)) stream.accept(reading(tiny, seq));
    assert.equal(stream.status(start + 3000, 1), 'live');
    assert.equal(stream.status(start + 3000, 2), 'stale');
    assert.equal(stream.cursor, 3);
});

test('cancellation before the first tick retains an empty view', () => {
    const stream = createStream();
    stream.control({ type: 'ready', runId: tiny.runId, state: 'PREPARED', lastSeq: 0 });
    assert.equal(stream.status(start), 'ready');
    stream.control({ type: 'status', runId: tiny.runId, state: 'CANCELLED', lastSeq: 0 });
    assert.equal(stream.status(start), 'cancelled');
    assert.equal(stream.request(), null);
    assert.deepEqual(stream.history(1), []);
});

test('a reconnect restores the applied prefix and requests a fresh bound', () => {
    const stream = createStream();
    stream.accept(reading(tiny, 1));
    stream.control({ type: 'ready', runId: tiny.runId, state: 'RUNNING', lastSeq: 4 });
    stream.accept(reading(tiny, 5));
    assert.deepEqual(stream.request(), [1, 4]);
    stream.reconnect();
    stream.control({ type: 'ready', runId: tiny.runId, state: 'COMPLETED', lastSeq: 6 });
    assert.equal(stream.pending.size, 0);
    assert.equal(stream.cursor, 1);
    assert.deepEqual(stream.history(1), [reading(tiny, 1)]);
    assert.deepEqual(stream.request(), [1, 6]);
});

test('old conflicts remain detectable after eviction from the 120-tick chart', () => {
    const run = { ...tiny, plannedTicks: 300 };
    const stream = createStream(run);
    for (const seq of range(1, 600)) stream.accept(reading(run, seq));
    assert.deepEqual(stream.history(2).map(item => item.tick), range(181, 300));
    stream.accept(reading(run, 1));
    assert.equal(stream.status(start + 299_000), 'live');
    stream.accept({ ...reading(run, 1), temperatureC: 37.2 });
    assert.equal(stream.status(start + 299_000), 'integrity-error');
    assert.equal(stream.cursor, 600);
});

test('the 2,001st pending reading triggers overflow without advancing the cursor', () => {
    const run = cases[1];
    const stream = createStream(run);
    for (const seq of range(2, 2001)) stream.accept(reading(run, seq));
    assert.equal(stream.pending.size, 2000);
    stream.accept(reading(run, 2002));
    assert.equal(stream.status(start), 'overflow');
    assert.equal(stream.cursor, 0);
    assert.ok(stream.pending.size <= 2000);
});

for (const [reason, invalid] of Object.entries({
    'changed upper bound': { through: 6 },
    'incorrect page cursor': { nextAfter: 1 },
    'inconsistent continuation': { hasMore: true },
    'reversed items': { items: [reading(tiny, 2), reading(tiny, 1)] },
    'sequence hole': { items: [reading(tiny, 1), reading(tiny, 3)] }
})) {
    test('reject malformed replay page with ' + reason, () => {
        const stream = createStream();
        stream.control({ type: 'ready', runId: tiny.runId, state: 'RUNNING', lastSeq: 2 });
        assert.deepEqual(stream.request(), [0, 2]);
        stream.page({
            items: [reading(tiny, 1), reading(tiny, 2)],
            through: 2,
            nextAfter: 2,
            hasMore: false,
            ...invalid
        });
        assert.equal(stream.status(start), 'consistency-error');
        assert.equal(stream.cursor, 0);
    });
}

test('an interrupted run cannot grow after its final position was announced', () => {
    const stream = createStream();
    stream.control({runId:tiny.runId,type:'ready',state:'INTERRUPTED',lastSeq:2});
    stream.control({runId:tiny.runId,type:'status',state:'INTERRUPTED',lastSeq:4});
    assert.equal(stream.error,'integrity-error');
});
