const byId = id => document.getElementById(id);
const filters = byId('filters');
const format = new Intl.NumberFormat('en-US', {maximumFractionDigits: 2});
const requestHeader = {'X-Inventory-Request': 'inventory-dashboard'};
let chartData = [];
let requestNumber = 0;
let activeEdit = '';
let publicDemo = false;

async function api(path, options = {}) {
    const response = await fetch(path, options);
    const data = await response.json();
    if (!response.ok) throw new Error(data.error || 'Request failed.');
    return data;
}

function status(message, error = false) {
    const node = byId('status');
    node.hidden = !message;
    node.textContent = message;
    node.classList.toggle('error', error);
}

async function action(button, task, report = error => status(error.message, true)) {
    button.disabled = true;
    try { await task(); }
    catch (error) { report(error); }
    finally { button.disabled = false; }
}

function selectOptions(select, label, pairs) {
    const value = select.value;
    select.replaceChildren(new Option(label, ''), ...pairs.map(([name, key]) => new Option(name, key)));
    if ([...select.options].some(option => option.value === value)) select.value = value;
}

function shift(day, delta) {
    const date = new Date(day + 'T00:00:00Z');
    date.setUTCDate(date.getUTCDate() + delta);
    return date.toISOString().slice(0, 10);
}

async function refresh(resetDates = false) {
    const meta = await api('/api/meta');
    if (meta.publicDemo) {
        byId('demo').hidden = true;
        document.querySelectorAll('[data-panel="imports"], [data-panel="experiments"]')
            .forEach(tab => { tab.hidden = true; });
    }
    publicDemo = meta.publicDemo;
    byId('db').textContent = meta.database + ' · ' + format.format(meta.operations) + ' operations';
    selectOptions(byId('sku'), 'All products', meta.products.map(p => [p.sku + ' · ' + p.name, p.sku]));
    selectOptions(byId('zone'), 'All zones', meta.zones.map(z => [z, z]));
    if (resetDates || !filters.elements.start.value) {
        const end = meta.max || new Date().toISOString().slice(0, 10);
        filters.elements.end.value = end;
        filters.elements.start.value = shift(end, -13);
        filters.elements.previousEnd.value = shift(end, -14);
        filters.elements.previousStart.value = shift(end, -27);
    }
    await dashboard();
}

function element(tag, text, className = '') {
    const node = document.createElement(tag);
    node.textContent = text;
    if (className) node.className = className;
    return node;
}

function valueText(value, rate = false) {
    return value == null ? '—' : format.format(value) + (rate ? '%' : '');
}

function signed(value) {
    return (value > 0 ? '+' : '') + format.format(value);
}

function metric(label, current, previous, rate = false) {
    const card = element('article', '', 'panel');
    let difference = '';
    if (current != null && previous != null) {
        difference = ' · ' + signed(current - previous);
        if (rate) difference += ' pp';
        else if (previous > 0) difference += ' (' + signed(100 * (current - previous) / previous) + '%)';
    }
    card.append(element('div', label, 'metric-label'),
        element('div', valueText(current, rate), 'metric-number'),
        element('div', 'Previous ' + valueText(previous, rate) + difference, 'metric-delta'));
    return card;
}

function row(values) {
    const tr = document.createElement('tr');
    values.forEach(value => tr.append(element('td', value)));
    return tr;
}

function emptyRow(text, columns) {
    const tr = row([text]);
    tr.firstChild.colSpan = columns;
    return tr;
}

async function dashboard() {
    const request = ++requestNumber;
    const data = await api('/api/dashboard?' + new URLSearchParams(new FormData(filters)));
    if (request !== requestNumber) return;
    const {current, previous} = data;
    const labels = [['Units purchased', 'purchased'], ['Units returned', 'returned'],
        ['Verified return rate', 'returnRate'], ['Net units sold', 'net']];
    byId('metrics').replaceChildren(...labels.map(([label, field]) =>
        metric(label, current[field], previous[field], field === 'returnRate')));
    const proxyNote = current.invoiced || previous.invoiced
        ? ' Invoiced units are included in purchased units. The return rate excludes invoice-only data.' : '';
    byId('extra').textContent = 'Cancelled units: ' + format.format(current.cancelled)
        + ' (previous ' + format.format(previous.cancelled) + ') · Not collected: '
        + format.format(current.notCollected) + ' (previous ' + format.format(previous.notCollected)
        + '). The return rate includes linked returns only.' + proxyNote;
    chartData = data.chart;
    drawChart();

    const entries = data.operations.map(op => {
        const tr = row([op.id, op.date, op.attributedDate, op.sku, op.zone,
            op.type.replaceAll('_', ' '), format.format(op.quantity)]);
        const button = element('button', 'Edit');
        button.type = 'button';
        button.addEventListener('click', () => {
            activeEdit = op.id;
            byId('edit-id').textContent = op.id;
            byId('edit-form').elements.quantity.value = op.quantity;
            byId('edit-error').textContent = '';
            byId('edit').showModal();
        });
        const cell = document.createElement('td');
        if (!publicDemo) cell.append(button);
        tr.append(cell);
        return tr;
    });
    byId('operations').replaceChildren(...(entries.length ? entries : [emptyRow('No operations in this period.', 8)]));
}

function drawChart() {
    const canvas = byId('chart');
    if (!canvas.clientWidth || !chartData.length) return;
    const width = canvas.clientWidth;
    const height = canvas.clientHeight;
    const scale = window.devicePixelRatio || 1;
    canvas.width = width * scale;
    canvas.height = height * scale;
    const ctx = canvas.getContext('2d');
    ctx.scale(scale, scale);
    const maximum = Math.max(1, ...chartData.flatMap(d => [d.purchased, d.returned, d.cancelled]));
    const top = 14, bottom = height - 26, left = 55, right = width - 10;
    ctx.font = '11px system-ui';
    ctx.fillStyle = '#aab3c0';
    ctx.strokeStyle = '#2a2e37';
    for (let i = 0; i <= 4; i++) {
        const y = bottom - (bottom - top) * i / 4;
        ctx.beginPath();
        ctx.moveTo(left, y);
        ctx.lineTo(right, y);
        ctx.stroke();
        ctx.fillText(format.format(maximum * i / 4), 0, y + 4);
    }
    const step = (right - left) / chartData.length;
    const bar = Math.min(step / 4, 23);
    const series = [['purchased', '#c8f277'], ['returned', '#a99afa'], ['cancelled', '#e0a86e']];
    chartData.forEach((d, i) => {
        const center = left + step * (i + .5);
        series.forEach(([field, color], offset) => {
            const size = (bottom - top) * d[field] / maximum;
            ctx.fillStyle = color;
            ctx.fillRect(center + (offset - 1.5) * bar, bottom - size, Math.max(1, bar - 1), size);
        });
        if (i % Math.max(1, Math.ceil(chartData.length / Math.max(2, Math.floor(width / 95)))) === 0) {
            ctx.fillStyle = '#aab3c0';
            ctx.fillText(d.start.slice(5), Math.min(right - 34, center - 14), height - 7);
        }
    });
}

function summary(info) {
    return info.added + ' added · ' + info.duplicates + ' duplicate · ' + info.invalid + ' invalid';
}

document.querySelectorAll('.tabs button').forEach(button => button.addEventListener('click', () => {
    document.querySelectorAll('.tabs button').forEach(tab => {
        const selected = tab === button;
        tab.classList.toggle('selected', selected);
        tab.setAttribute('aria-pressed', selected);
        byId(tab.dataset.panel).hidden = !selected;
    });
    drawChart();
}));

filters.addEventListener('submit', event => {
    event.preventDefault();
    action(event.submitter, async () => { status(''); await dashboard(); });
});

byId('demo').addEventListener('click', event => action(event.currentTarget, async () => {
    status('Loading real UCI transactions…');
    const info = await api('/api/demo', {method: 'POST', headers: requestHeader});
    await refresh(true);
    status('UCI sample · ' + summary(info.activity) + '.');
}));

document.querySelectorAll('.importer').forEach(form => form.addEventListener('submit', event => {
    event.preventDefault();
    const output = form.querySelector('pre');
    action(event.submitter, async () => {
        const file = form.querySelector('input').files[0];
        if (!file) return;
        const info = await api('/api/import?type=' + form.dataset.import, {
            method: 'POST', headers: requestHeader, body: file
        });
        output.textContent = [summary(info), ...info.errors].join('\n');
        await refresh(form.dataset.import === 'activity' && info.added > 0);
    }, error => { output.textContent = error.message; });
}));

byId('close-edit').addEventListener('click', () => byId('edit').close());
byId('edit-form').addEventListener('submit', event => {
    event.preventDefault();
    action(event.submitter, async () => {
        const quantity = event.target.elements.quantity.value;
        await api('/api/correct?' + new URLSearchParams({id: activeEdit, quantity}),
            {method: 'POST', headers: requestHeader});
        byId('edit').close();
        status('Quantity corrected.');
        await dashboard();
    }, error => { byId('edit-error').textContent = error.message; });
});

byId('run').addEventListener('click', event => action(event.currentTarget, async () => {
    byId('results').replaceChildren(emptyRow('Running…', 6));
    const results = await api('/api/benchmark');
    byId('results').replaceChildren(...results.map(r => row([
        format.format(r.queries), format.format(r.updates), r.days,
        r.fenwickMs.toFixed(4) + ' ms', r.prefixMs.toFixed(4) + ' ms',
        r.validated ? 'All results match' : 'Mismatch'
    ])));
}, error => { byId('results').replaceChildren(emptyRow(error.message, 6)); }));

window.addEventListener('resize', drawChart);
refresh().catch(error => status(error.message, true));
