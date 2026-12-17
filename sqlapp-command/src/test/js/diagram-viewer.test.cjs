// Run with: node --test sqlapp-command/src/test/js/diagram-viewer.test.cjs
const { test } = require('node:test');
const assert = require('node:assert/strict');
const { readFileSync } = require('node:fs');
const { resolve } = require('node:path');
const { runInNewContext } = require('node:vm');

const template = readFileSync(resolve(__dirname,
    '../../main/resources/com/sqlapp/data/db/command/html/incDiagramScript.html'), 'utf8');
const script = template.match(/<script>([\s\S]*)<\/script>/)[1];

function viewer(width = 1000, height = 500, visible = true, svg, initialState = null) {
    const elements = {};
    const controls = {
        querySelector(selector) { return elements[selector] ||= { setAttribute() {} }; },
        addEventListener(type, listener) { this[type] = listener; }
    };
    const frame = {
        style: { width: width + 'px', height: height + 'px' },
        title: 'Relationships', src: 'file:///example/diagrams/orders.svg',
        before() {}
    };
    if (svg) {
        frame.previousElementSibling = { matches() { return true; }, content: { textContent: '<svg/>' }, remove() {} };
        frame.addEventListener = (type, listener) => { frame.load = listener; };
        frame.contentDocument = { querySelector() { return svg; }, documentElement: pointerTarget() };
        elements['.diagram-search'] = searchElement();
    }
    const nodes = [];
    const navigation = { state: initialState, replaceState(state) { this.state = state; } };
    const lifecycle = {};
    let resized;
    runInNewContext(script, {
        document: {
            getElementById() { return { content: { firstElementChild: {
                cloneNode() { return controls; }
            } } }; },
            querySelectorAll() { return [frame]; },
            createElement() {
                const node = {
                    style: {}, clientWidth: visible ? 500 : 0,
                    clientHeight: visible ? 300 : 0, scrollLeft: 0, scrollTop: 0,
                    appendChild() {}, setAttribute() {}, ...pointerTarget()
                };
                nodes.push(node);
                return node;
            }
        },
        ResizeObserver: class {
            constructor(callback) { resized = callback; }
            observe() {}
        }, URL, history: navigation, window: { addEventListener(type, listener) { lifecycle[type] = listener; } }
    });
    if (svg) frame.load();
    return {
        frame, nodes, elements, controls, history: navigation, lifecycle, resize: () => resized(),
        action(action) { controls.click({ target: {
            getAttribute() { return action; }
        } }); }
    };
}

function pointerTarget() {
    const classes = new Set();
    const captures = new Set();
    return {
        listeners: {},
        classList: { toggle(name, enabled) { enabled ? classes.add(name) : classes.delete(name); },
            add(name) { classes.add(name); }, remove(name) { classes.delete(name); },
            contains(name) { return classes.has(name); } },
        addEventListener(type, listener) { this.listeners[type] = listener; },
        setPointerCapture(id) { captures.add(id); },
        hasPointerCapture(id) { return captures.has(id); },
        releasePointerCapture(id) { captures.delete(id); }
    };
}

function pointer(type, x, y, extra = {}) {
    return { type, screenX: x, screenY: y, pointerId: 1, isPrimary: true, button: 0, buttons: 1,
        detail: 1, prevented: false, stopped: false,
        preventDefault() { this.prevented = true; },
        stopImmediatePropagation() { this.stopped = true; }, ...extra };
}

test('pans inside a scaled iframe, suppresses drag clicks, and releases capture', () => {
    const f = searchFixture();
    const v = viewer(2000, 1200, true, f.svg);
    const target = v.frame.contentDocument.documentElement;
    assert.equal(target.classList.contains('diagram-panning'), true);
    const down = pointer('pointerdown', 200, 200);
    target.listeners.pointerdown(down);
    assert.equal(down.prevented, true);
    target.listeners.pointermove(pointer('pointermove', 198, 200));
    assert.equal(target.hasPointerCapture(1), false);
    target.listeners.pointermove(pointer('pointermove', 100, 150));
    assert.equal(v.nodes[0].scrollLeft, 100);
    assert.equal(v.nodes[0].scrollTop, 50);
    assert.equal(target.hasPointerCapture(1), true);
    // Scrolling uses screen distance, independently of iframe zoom and local coordinates.
    target.listeners.pointermove(pointer('pointermove', 90, 140, { clientX: 999 }));
    assert.equal(v.nodes[0].scrollLeft, 110);
    target.listeners.pointerup(pointer('pointerup', 90, 140));
    assert.equal(target.hasPointerCapture(1), false);
    const click = pointer('click', 90, 140);
    target.listeners.click(click);
    assert.equal(click.prevented, true);
    assert.equal(click.stopped, true);
    target.listeners.keydown({ key: 'Escape' });
    assert.equal(target.classList.contains('diagram-panning'), false);
    v.action('pan');
    v.controls.keydown({ key: 'Escape' });
    assert.equal(target.classList.contains('diagram-panning'), false);
});

test('normal clicks, secondary buttons and inactive mode preserve link and text behavior', () => {
    const v = viewer();
    const target = v.nodes[0];
    v.action('pan');
    const down = pointer('pointerdown', 100, 100);
    target.listeners.pointerdown(down);
    assert.equal(down.prevented, false);
    v.action('pan');
    target.listeners.pointerdown(pointer('pointerdown', 100, 100, { button: 2 }));
    target.listeners.pointermove(pointer('pointermove', 50, 50));
    assert.equal(target.scrollLeft, 0);
    target.listeners.pointerdown(pointer('pointerdown', 100, 100));
    target.listeners.pointerup(pointer('pointerup', 100, 100));
    const click = pointer('click', 100, 100);
    target.listeners.click(click);
    assert.equal(click.prevented, false);
    target.listeners.pointerdown(pointer('pointerdown', 100, 100));
    target.listeners.pointermove(pointer('pointermove', 50, 50));
    target.listeners.pointercancel(pointer('pointercancel', 50, 50));
    assert.equal(target.hasPointerCapture(1), false);
    target.listeners.pointermove(pointer('pointermove', 20, 20));
    assert.equal(target.scrollLeft, 50);
    const keyboardClick = pointer('click', 0, 0, { detail: 0 });
    target.listeners.click(keyboardClick);
    assert.equal(keyboardClick.prevented, false);
});

function searchElement() {
    return {
        children: [], style: {}, value: '', textContent: 'Select a table', listeners: {},
        querySelector(selector) { return (this.elements ||= {})[selector] ||= searchElement(); },
        addEventListener(type, listener) { this.listeners[type] = listener; },
        replaceChildren() { this.children = []; this.value = ''; },
        appendChild(child) { this.children.push(child); },
        get options() { return this.children; },
        set selectedIndex(index) { this.value = this.children[index].value; },
        focus() {}
    };
}

function searchFixture() {
    const tables = ['CUSTOMERS', 'ORDERS', 'UNRELATED'].map((name, index) => ({
        dataset: { tableKey: 'key' + index, catalogName: 'DB', schemaName: 'PUBLIC',
            tableName: name, logicalName: index === 1 ? '受注<&>' : '' },
        style: {}, border: { style: {} }, querySelector() { return this.border; },
        getBoundingClientRect() { return { left: 900, top: 500, width: 100, height: 100 }; }
    }));
    const relations = [
        { dataset: { source: 'key0', target: 'key1' }, style: {} },
        { dataset: { source: 'key2', target: 'key2' }, style: {} }
    ];
    const link = { href: '../tables/orders.html', listeners: {},
        addEventListener(type, listener) { this.listeners[type] = listener; },
        setAttribute(key, value) { this[key] = value; },
        getAttribute(key) { return this[key]; } };
    const svg = { querySelectorAll(selector) {
        return selector === '[data-table-key]' ? tables : selector === 'a[href]' ? [link] : relations;
    } };
    return { tables, relations, link, svg };
}

test('embedded table links navigate the top-level page and restore the ER history entry', () => {
    const f = searchFixture();
    const v = viewer(2000, 1200, true, f.svg, { unrelated: 'retained' });
    assert.equal(f.link.target, '_top');
    assert.equal(f.link.href, 'file:///example/tables/orders.html');
    const input = v.elements['.diagram-search'].querySelector('input');
    input.value = '受注'; input.listeners.input();
    input.listeners.keydown({ key: 'Enter' });
    v.action('in'); v.action('pan');
    v.nodes[0].scrollLeft = 550; v.nodes[0].scrollTop = 330;
    f.link.listeners.click();
    assert.equal(v.history.state.unrelated, 'retained');
    const restoredFixture = searchFixture();
    const restored = viewer(2000, 1200, true, restoredFixture.svg, v.history.state);
    assert.equal(restored.frame.style.transform, 'scale(1.25)');
    assert.equal(restored.nodes[0].scrollLeft, 550);
    assert.equal(restored.nodes[0].scrollTop, 330);
    assert.equal(restored.elements['.diagram-search'].querySelector('input').value, '受注');
    assert.equal(restored.elements['.diagram-search'].querySelector('select').value, 'key1');
    assert.equal(restoredFixture.tables[1].border.style.stroke, '#0969da');
    assert.equal(restored.frame.contentDocument.documentElement.classList.contains('diagram-panning'), false);
});

test('restoration waits for hidden diagrams to become visible and pagehide retains state', () => {
    const state = { sqlappDiagramViews: { 'file:///example/diagrams/orders.svg': {
        scale: 2, fitting: false, left: 300, top: 100, panEnabled: true, search: '', selected: ''
    } } };
    const v = viewer(2000, 1200, false, searchFixture().svg, state);
    assert.equal(v.frame.style.transform, undefined);
    v.nodes[0].clientWidth = 500; v.nodes[0].clientHeight = 300;
    v.resize();
    assert.equal(v.frame.style.transform, 'scale(2)');
    assert.equal(v.nodes[0].scrollLeft, 300);
    v.nodes[0].scrollLeft = 400;
    v.lifecycle.pagehide();
    assert.equal(v.history.state.sqlappDiagramViews[v.frame.src].left, 400);
    v.resize();
    assert.equal(v.nodes[0].scrollLeft, 400);
});

test('searches physical and logical names, moves to a result, and clears highlighting', () => {
    const f = searchFixture();
    const v = viewer(2000, 1200, true, f.svg);
    const search = v.elements['.diagram-search'];
    const input = search.querySelector('input');
    const select = search.querySelector('select');
    assert.match(v.frame.srcdoc, /<svg\/>/);
    assert.equal(f.link.href, 'file:///example/tables/orders.html');
    assert.equal(search.hidden, false);
    assert.equal(select.options.length, 4);
    input.value = '受注';
    input.listeners.input();
    assert.equal(select.options.length, 2);
    assert.match(select.options[1].textContent, /受注<&>/);
    input.listeners.keydown({ key: 'Enter' });
    assert.equal(v.frame.style.transform, 'scale(1)');
    assert.equal(v.nodes[0].scrollLeft, 700);
    assert.equal(f.tables[1].border.style.stroke, '#0969da');
    assert.equal(f.tables[0].style.opacity, '');
    assert.equal(f.tables[2].style.opacity, '0.2');
    assert.equal(f.relations[0].style.opacity, '');
    assert.equal(f.relations[1].style.opacity, '0.12');
    search.querySelector('.diagram-clear').listeners.click();
    assert.equal(select.options.length, 4);
    assert.equal(f.tables[2].style.opacity, '');
    assert.equal(f.tables[1].border.style.stroke, '');
    input.value = '  public.ordERS  ';
    input.listeners.input();
    assert.equal(select.options.length, 2);
    input.value = 'missing';
    input.listeners.input();
    assert.equal(select.disabled, true);
    assert.equal(search.querySelector('.diagram-matches').textContent, '0 / 3');
    input.listeners.keydown({ key: 'Enter' });
});

test('keeps same-named tables distinct and highlights only direct relationships', () => {
    const f = searchFixture();
    f.tables[2].dataset.tableName = 'ORDERS';
    f.tables[2].dataset.schemaName = 'OTHER';
    f.relations[1].dataset = { source: 'key1', target: 'key2' };
    const v = viewer(2000, 1200, true, f.svg);
    const search = v.elements['.diagram-search'];
    const input = search.querySelector('input');
    const select = search.querySelector('select');
    input.value = 'orders';
    input.listeners.input();
    assert.equal(select.options.length, 3);
    assert.notEqual(select.options[1].value, select.options[2].value);
    assert.match(select.options[1].textContent, /PUBLIC/);
    assert.match(select.options[2].textContent, /OTHER/);
    input.value = '';
    input.listeners.input();
    select.value = 'key0';
    select.listeners.change();
    assert.equal(f.tables[1].style.opacity, '');
    assert.equal(f.tables[2].style.opacity, '0.2');
    assert.equal(f.relations[1].style.opacity, '0.12');
    select.value = 'key2';
    select.listeners.change();
    assert.equal(f.tables[2].border.style.stroke, '#0969da');
    assert.equal(f.tables[0].style.opacity, '0.2');
});

test('fits the whole diagram and preserves external SVG fallback links', () => {
    const v = viewer();
    assert.equal(v.frame.style.transform, 'scale(0.5)');
    assert.equal(v.nodes[1].style.width, '500px');
    assert.equal(v.elements.output.textContent, '50%');
    assert.equal(v.elements['.diagram-open'].href, v.frame.src);
    assert.equal(v.elements['.diagram-download'].href, v.frame.src);
});

test('fits a hidden tab when shown, and responds to resizing only in fit mode', () => {
    const v = viewer(1000, 500, false);
    assert.equal(v.frame.style.transform, undefined);
    v.nodes[0].clientWidth = 500;
    v.nodes[0].clientHeight = 300;
    v.resize();
    assert.equal(v.frame.style.transform, 'scale(0.5)');
    v.action('actual');
    v.nodes[0].clientWidth = 250;
    v.resize();
    assert.equal(v.frame.style.transform, 'scale(1)');
    v.action('fit');
    assert.equal(v.frame.style.transform, 'scale(0.25)');
});

test('limits manual zoom, restores actual size, and fits tall or small diagrams', () => {
    const v = viewer();
    for (let i = 0; i < 50; i++) v.action('in');
    assert.equal(v.frame.style.transform, 'scale(4)');
    assert.equal(v.elements['[data-diagram-action="in"]'].disabled, true);
    for (let i = 0; i < 50; i++) v.action('out');
    assert.equal(v.frame.style.transform, 'scale(0.05)');
    assert.equal(v.elements['[data-diagram-action="out"]'].disabled, true);
    v.action('actual');
    assert.equal(v.frame.style.transform, 'scale(1)');
    assert.equal(viewer(100, 100).frame.style.transform, 'scale(1)');
    assert.equal(viewer(100, 1000).frame.style.transform, 'scale(0.3)');
});

test('leaves frames without usable dimensions unchanged', () => {
    assert.equal(viewer(0, 500).nodes.length, 0);
    assert.equal(viewer(1000, NaN).nodes.length, 0);
});
