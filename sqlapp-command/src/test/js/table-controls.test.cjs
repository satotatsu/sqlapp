const { test } = require('node:test');
const assert = require('node:assert/strict');
const { readFileSync } = require('node:fs');
const { resolve } = require('node:path');
const { runInNewContext } = require('node:vm');
const source = readFileSync(resolve(__dirname,
    '../../main/resources/com/sqlapp/data/db/command/html/incScript.html'), 'utf8');
const script = source.match(/<script>([\s\S]*)<\/script>/)[1];

class Node {
    constructor(tag, text = '') {
        this.tagName = tag.toUpperCase(); this.children = []; this.dataset = {}; this.className = '';
        this.listeners = {}; this.attributes = {}; this.rowSpan = 1; this.colSpan = 1;
        this.style = { display: '', removeProperty(key) { delete this[key]; } };
        this._text = text;
    }
    get firstChild() { return this.children[0]; }
    get textContent() { return this._text + this.children.map(child => child.textContent).join(''); }
    appendChild(child) {
        if (child.parent) child.parent.children.splice(child.parent.children.indexOf(child), 1);
        this.children.push(child); child.parent = this; return child;
    }
    get cells() { return this.children; }
    get rows() { return this.children; }
    setAttribute(key, value) { this.attributes[key] = value; }
    getAttribute(key) { return this.attributes[key]; }
    addEventListener(type, listener) { this.listeners[type] = listener; }
    closest() { return this.table; }
    querySelector() { return this.children.find(child => ['A', 'INPUT', 'BUTTON', 'SELECT'].includes(child.tagName)); }
}

function header(text, key, options = {}) {
    const cell = new Node('th'); cell.appendChild(new Node('text', text));
    cell.className = '_col_' + key + '_'; Object.assign(cell, options); return cell;
}
function fixture(headers, values) {
    const table = new Node('table');
    table.tHead = new Node('thead');
    headers.forEach(cells => { const row = table.tHead.appendChild(new Node('tr')); cells.forEach(c => row.appendChild(c)); });
    const body = new Node('tbody'); table.tBodies = [body];
    values.forEach(values => {
        const row = body.appendChild(new Node('tr'));
        values.forEach((value, index) => {
            const cell = row.appendChild(new Node('td', value)); cell.className = '_col_c' + index + '_';
        });
    });
    const all = () => [...table.tHead.rows, ...body.rows].flatMap(row => row.cells);
    table.querySelectorAll = () => all();
    all().forEach(cell => { cell.table = table; });
    const content = new Node('div');
    const filter = { nextElementSibling: table, querySelector: () => content };
    return { table, body, content, filter };
}
function start(f) {
    runInNewContext(script, { document: { documentElement: { lang: 'ja' },
        querySelectorAll: () => [f.filter], createElement: tag => new Node(tag),
        createTextNode: text => new Node('text', text) } });
}
const button = cell => cell.children.find(child => child.tagName === 'BUTTON');

test('column visibility respects defaults, grouped keys and literal labels', () => {
    const name = header('名前<&>', 'c0');
    const group = header('Specifics', 'c1', { colSpan: 2 }); group.style.display = 'none';
    const a = header('A', 'c1'); a.style.display = 'none';
    const b = header('B', 'c1'); b.style.display = 'none';
    const f = fixture([[name, group], [a, b]], [['日本語', 'A', 'B']]);
    f.body.rows[0].cells[2].className = '_col_c1_';
    start(f);
    assert.equal(f.content.children.length, 2);
    assert.equal(f.content.children[0].textContent, ' 名前<&>');
    assert.equal(f.body.rows[0].cells[0].hidden, false);
    assert.equal(f.body.rows[0].cells[1].hidden, true);
    const checkbox = f.content.children[1].children[0];
    assert.equal(checkbox.checked, false);
    checkbox.checked = true; checkbox.listeners.change();
    assert.equal(group.hidden, false);
    assert.equal(a.hidden, false);
    assert.equal(f.body.rows[0].cells[2].hidden, false);
    assert.notEqual(group.style.display, 'none');
});

test('sorts exact large numbers and decimals, keeps empty values last and hidden rows intact', () => {
    const cell = header('Number', 'c0');
    const f = fixture([[cell]], [['9007199254740993'], ['2.9'], ['2.10'], ['-2.10'], [''], ['9007199254740992'], ['1,000']]);
    f.body.rows[1].hidden = true;
    const hidden = f.body.rows[1];
    start(f); button(cell).listeners.click();
    assert.deepEqual(f.body.rows.map(row => row.cells[0].textContent),
        ['-2.10', '2.10', '2.9', '1,000', '9007199254740992', '9007199254740993', '']);
    assert.equal(hidden.hidden, true);
    assert.equal(cell.getAttribute('aria-sort'), 'ascending');
    button(cell).listeners.click();
    assert.equal(f.body.rows[0].cells[0].textContent, '9007199254740993');
    assert.equal(f.body.rows.at(-1).cells[0].textContent, '');
    assert.equal(cell.getAttribute('aria-sort'), 'descending');
});

test('maps grouped and rowspan headers to the correct body columns', () => {
    const name = header('Name', 'c0', { rowSpan: 2 });
    const group = header('Size', 'size', { colSpan: 2 });
    const length = header('Length', 'c1'); const scale = header('Scale', 'c2');
    const f = fixture([[name, group], [length, scale]], [['Table10', '1', '2'], ['Table2', '2', '1']]);
    start(f);
    assert.equal(button(group), undefined);
    button(scale).listeners.click();
    assert.equal(f.body.rows[0].cells[0].textContent, 'Table2');
    button(length).listeners.click();
    assert.equal(f.body.rows[0].cells[0].textContent, 'Table10');
    assert.equal(scale.getAttribute('aria-sort'), 'none');
    button(name).listeners.click();
    assert.equal(f.body.rows[0].cells[0].textContent, 'Table2');
});

test('sort ties are stable, supports sort values, and preserves multiple body sections', () => {
    const cell = header('Name', 'c0');
    const f = fixture([[cell]], [['Same'], ['Same'], ['Earlier']]);
    const first = f.body.rows[0]; const second = f.body.rows[1];
    f.body.rows[2].cells[0].dataset.sortValue = 'ZZZ';
    const other = new Node('tbody'); f.table.tBodies.push(other);
    const row = other.appendChild(new Node('tr')); row.appendChild(new Node('td', 'Other'));
    start(f); button(cell).listeners.click();
    assert.equal(f.body.rows[0], first); assert.equal(f.body.rows[1], second);
    assert.equal(other.rows[0], row);
});

test('single-column group titles stay labels and rowspan-zero body groups are not split', () => {
    const group = header('Group', 'c0'); const leaf = header('Value', 'c0');
    const f = fixture([[group], [leaf]], [['2'], ['1']]);
    start(f);
    assert.equal(button(group), undefined);
    assert.ok(button(leaf));
    const spanning = fixture([[header('Group', 'c0')]], [['2'], ['1']]);
    spanning.body.rows[0].cells[0].rowSpan = 0;
    start(spanning);
    assert.equal(button(spanning.table.tHead.rows[0].cells[0]), undefined);
});

test('disabled sorting and spanning body cells preserve row order with working column filters', () => {
    for (const disabled of [true, false]) {
        const cell = header('Order', 'c0');
        const f = fixture([[cell]], [['2'], ['1']]);
        if (disabled) f.table.dataset.sortable = 'false';
        else f.body.rows[0].cells[0].rowSpan = 2;
        start(f); assert.equal(button(cell), undefined);
        const checkbox = f.content.children[0].children[0];
        checkbox.checked = false; checkbox.listeners.change();
        assert.equal(cell.hidden, true);
        assert.equal(f.body.rows[0].cells[0].textContent, '2');
    }
});
