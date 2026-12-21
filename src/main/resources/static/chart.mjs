const svg = document.querySelector('#trend');
const tbody = document.querySelector('tbody');
const history = document.querySelector('#history');

export function elapsed(seconds) {
    return [Math.floor(seconds / 60), seconds % 60].map(v => String(v).padStart(2, '0')).join(':');
}

function shape(name, attributes, text = '') {
    const element = document.createElementNS(svg.namespaceURI, name);
    for (const [key, value] of Object.entries(attributes)) element.setAttribute(key, value);
    element.textContent = text;
    svg.append(element);
    return element;
}

function label(x, y, text, anchor = 'middle', color = '#fff') {
    shape('text', {x, y, 'text-anchor': anchor, fill: color, 'font-size': svg.clientWidth < 500 ? 12 : 16}, text);
}

export function renderChart(stream, patient) {
    const {patientCount, startedAt, periodMs} = stream.run;
    const through = Math.ceil(stream.committed / patientCount);
    const first = Math.max(1, through - 119);
    const samples = new Map(stream.history(patient).map(item => [item.tick, item]));
    const w = svg.clientWidth;
    const h = svg.clientHeight;
    const left = 34, right = w - 24, bottom = h - 36;
    const x = t => left + (t - first) * (right - left) / Math.max(1, through - first);
    const values = [...samples.values()].map(item => item.heartRateBpm);
    const low = Math.min(65, ...values), high = Math.max(85, ...values);
    const y = bpm => bottom - (bpm-low) / (high-low) * (bottom - 26);

    svg.replaceChildren();
    const pattern = shape('pattern', {id:'hatch',width:10,height:10,patternUnits:'userSpaceOnUse'});
    pattern.append(shape('path',{d:'M0 10L10 0',stroke:'#ffffff55'}));
    for (const bpm of [low, Math.round((low+high)/2), high]) {
        label(left-8, y(bpm)+5, bpm, 'end');
        shape('line', {x1:left, x2:right, y1:y(bpm), y2:y(bpm), stroke:'#ffffff66','stroke-dasharray':'5 5'});
    }
    const divisions = Math.min(through-first, w < 520 ? 2 : 5);
    for (let i=0; i<=divisions; i++) {
        const tick = first + Math.round(i*(through-first)/Math.max(1,divisions));
        label(x(tick), h-8, elapsed(tick-1));
    }
    if (!through) label(w/2, bottom/2, 'Waiting for first sample');
    let points = [];
    function drawSegment() {
        if (!points.length) return;
        const [cx, cy] = points.at(-1);
        shape('polygon', {points:[...points,[cx,bottom],[points[0][0],bottom]].join(' '),fill:'#ff95c940'});
        shape('polyline',{points:points.join(' '),fill:'none',stroke:'#ff9dcd','stroke-width':4,'stroke-linejoin':'round'});
        shape('circle',{cx,cy,r:5,fill:'#ffb3da'});
        points = [];
    }
    let gapStart;
    for (let t=first; t<=through; t++) {
        const item = samples.get(t);
        if (item) points.push([x(t), y(item.heartRateBpm)]);
        else {
            drawSegment();
            gapStart ??= t;
            if (t === through || samples.has(t+1)) {
                const start = x(gapStart);
                const width = Math.max(3,x(t)-start);
                shape('rect',{x:start, y:15, width, height:bottom-10,fill:'url(#hatch)'});
                shape('line',{x1:start,x2:start,y1:15,y2:bottom+5,stroke:'#ffe899','stroke-width':2,'stroke-dasharray':'5 4'});
                if (width > 95) label(start+width/2,bottom/2+12,(t-gapStart+1)+' s gap','middle','#ffe899');
                gapStart = undefined;
            }
        }
    }
    drawSegment();
    if (!history.open) return;
    const fragment = document.createDocumentFragment();
    for (let t=through; t>=first; t--) {
        const item = samples.get(t);
        const row = document.createElement('tr');
        const time = startedAt ? new Date(Date.parse(startedAt)+(t-1)*periodMs).toISOString() : '—';
        for (const value of [t, item?.seq ?? 'Missing', time, item?.heartRateBpm, item?.spo2Pct, item?.temperatureC?.toFixed(1)]) {
            const cell = document.createElement('td');
            cell.textContent = value ?? '—';
            row.append(cell);
        }
        fragment.append(row);
    }
    tbody.replaceChildren(fragment);
}
