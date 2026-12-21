const terminal = new Map([
    ['COMPLETED', 'finished'], ['INTERRUPTED', 'interrupted'], ['CANCELLED', 'cancelled']
]);

function fingerprint(item) {
    return JSON.stringify([item.generatedAt, item.heartRateBpm, item.spo2Pct, item.temperatureC]);
}

export class Stream {
    cursor = 0;
    committed = 0;
    pending = new Map();
    applied = [];
    traces = new Map();
    pass = null;
    error = null;

    constructor(run, onApply = () => {}) {
        this.run = {...run};
        this.onApply = onApply;
        this.total = run.plannedTicks * run.patientCount;
    }

    history(patientNo) {
        return this.traces.get(patientNo) ?? [];
    }

    control({runId, type, state, lastSeq}) {
        if (this.error) return;
        if (runId !== this.run.runId || !['ready', 'status'].includes(type)
                || !['PREPARED', 'RUNNING', ...terminal.keys()].includes(state)
                || !Number.isInteger(lastSeq) || lastSeq < this.committed || lastSeq > this.total
                || (terminal.has(this.run.state) && state !== this.run.state)
                || (this.finalSeq !== undefined && lastSeq !== this.finalSeq)
                || lastSeq % this.run.patientCount !== 0
                || (state === 'COMPLETED' && lastSeq !== this.total)
                || (state === 'PREPARED' && lastSeq !== 0)) {
            this.error = 'integrity-error';
            return;
        }
        this.run.state = state;
        if (terminal.has(state)) this.finalSeq = lastSeq;
        this.committed = Math.max(this.committed, lastSeq);
        this.request();
    }

    valid(item) {
        const n = this.run.patientCount;
        return item?.type === 'reading' && item.runId === this.run.runId
            && Number.isInteger(item.seq) && item.seq > 0 && item.seq <= this.total
            && item.patientNo === 1 + (item.seq - 1) % n
            && item.tick === Math.ceil(item.seq / n)
            && typeof item.generatedAt === 'string' && /^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(\.\d{3})?Z$/.test(item.generatedAt)
            && Number.isFinite(Date.parse(item.generatedAt))
            && Number.isInteger(item.heartRateBpm) && item.heartRateBpm > 0 && item.heartRateBpm <= 32767
            && Number.isInteger(item.spo2Pct) && item.spo2Pct >= 0 && item.spo2Pct <= 100
            && Number.isFinite(item.temperatureC) && Math.abs(item.temperatureC) < 1000
            && Number.isInteger(item.temperatureC * 10);
    }

    accept(item) {
        if (this.error) return;
        if (!this.valid(item) || (terminal.has(this.run.state) && item.seq > this.committed)) {
            this.error = 'integrity-error';
            return;
        }
        const {seq} = item;
        if (seq <= this.cursor || this.pending.has(seq)) {
            const previous = this.applied[seq] ?? fingerprint(this.pending.get(seq));
            if (previous !== fingerprint(item)) this.error = 'integrity-error';
            return;
        }
        this.committed = Math.max(this.committed, seq);
        if (seq > this.cursor + 1) {
            if (this.pending.size >= 2000) {
                this.pending.clear();
                this.error = 'overflow';
            } else {
                this.pending.set(seq, item);
            }
            return;
        }
        // Only a contiguous prefix is safe to use as the next reconnect cursor.
        while (item) {
            this.cursor = item.seq;
            this.applied[item.seq] = fingerprint(item);
            this.pending.delete(item.seq);
            const trace = this.history(item.patientNo);
            trace.push(item);
            if (trace.length > 120) trace.shift();
            this.traces.set(item.patientNo, trace);
            this.onApply(item);
            item = this.pending.get(this.cursor + 1);
        }
    }

    request() {
        if (this.error) return null;
        if (!this.pass && this.cursor < this.committed) this.pass = [this.cursor, this.committed];
        return this.pass;
    }

    page(page) {
        if (this.error) return;
        const [after, through] = this.pass ?? [];
        if (!this.pass || page?.through !== through || !Array.isArray(page.items)
                || (page.after !== undefined && page.after !== after)
                || page.items.length < 1 || page.items.length > 100
                || page.nextAfter !== after + page.items.length || page.nextAfter > through
                || page.hasMore !== (page.nextAfter < through)
                || page.items.some((item, index) => item?.seq !== after + index + 1)) {
            this.error = 'consistency-error';
            return;
        }
        for (const item of page.items) this.accept(item);
        this.pass = page.hasMore ? [page.nextAfter, through] : null;
    }

    reconnect() {
        this.pending.clear();
        this.error = null;
        this.pass = null;
    }

    status(nowMs, patientNo = 1) {
        if (this.error) return this.error;
        if (this.cursor < this.committed || this.pass) return 'catching-up';
        if (terminal.has(this.run.state)) return terminal.get(this.run.state);
        if (this.run.state === 'PREPARED') return 'ready';
        const sample = this.history(patientNo).at(-1);
        const scheduled = Date.parse(this.run.startedAt) + ((sample?.tick ?? 1) - 1) * this.run.periodMs;
        return nowMs - scheduled >= 3000 ? 'stale' : 'live';
    }
}
