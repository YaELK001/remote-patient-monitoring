import test from 'node:test';
import assert from 'node:assert/strict';
import metrics from '../../../experiments/metrics.cjs';
const plan = {runId:'demo',patientCount:1,plannedTicks:3,startedAt:new Date(0).toISOString()};
const rows = [1,2].map(seq=>({runId:'demo',seq,tick:seq,patientNo:1,generatedAt:0,
    heartRateBpm:78,spo2Pct:95,temperatureC:36.4}));
function event(channel,seq,time) {
    return {channel,time,mono:time,item:{...rows[seq-1],generatedAt:plan.startedAt}};
}

test('replay coverage keeps the original planned denominator for an interrupted run',()=>{
    const result = metrics.summarize(plan,rows,[
        event('live',1,20),event('applied',1,21),event('history',1,1100),
        event('history',2,1100),event('applied',2,1101),event('live',2,1300)
    ],1200);
    assert.equal(result.onTime,1);
    assert.equal(result.replayOnly,1);
    assert.equal(result.duplicates,1);
    assert.equal(result.received,2);
    assert.equal(result.applied,2);
    assert.equal(result.planned,3);
    assert.equal(result.integrity,false);
});

test('rejects duplicate applications, wrong payloads and negative latency',()=>{
    const wrong = event('history',1,13);
    wrong.item.temperatureC = 44;
    const result = metrics.summarize(plan,rows,[event('live',1,10),event('applied',1,10),
        event('applied',1,11),wrong,event('live',2,14)],1200);
    assert.equal(result.repeated,1);
    assert.equal(result.mismatches,1);
    assert.equal(result.clockError,true);
    assert.equal(result.p95,null);
    assert.equal(result.integrity,false);
});
