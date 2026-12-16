// No DOM library or CDN is required: run with node --test sqlapp-command/src/test/js/*.test.cjs
const { test } = require('node:test');
const assert = require('node:assert/strict');
const { readFileSync } = require('node:fs');
const { resolve } = require('node:path');
const { runInNewContext } = require('node:vm');
const template = readFileSync(resolve(__dirname,
    '../../main/resources/com/sqlapp/data/db/command/html/incNavigationScript.html'), 'utf8');
const script = template.match(/<script>([\s\S]*)<\/script>/)[1];

class Element {
    constructor(classes = [], id = '') {
        this.children = [];
        this.id = id;
        this.attributes = {};
        this.dataset = {};
        this.listeners = {};
        this.hidden = false;
        const set = new Set(classes);
        this.classList = { contains: name => set.has(name),
            toggle: (name, on) => on ? set.add(name) : set.delete(name) };
    }
    append(child) { this.children.push(child); child.parentElement = this; return child; }
    get nextElementSibling() {
        const siblings = this.parentElement?.children || [];
        return siblings[siblings.indexOf(this) + 1];
    }
    setAttribute(key, value) { this.attributes[key] = value; }
    getAttribute(key) { return this.attributes[key]; }
    hasAttribute(key) { return key in this.attributes; }
    addEventListener(type, listener) { this.listeners[type] = listener; }
    contains(node) { return this === node || this.children.some(child => child.contains(node)); }
    querySelector(selector) {
        const cls = selector.split('.').pop();
        return this.children.find(child => child.classList.contains(cls));
    }
    querySelectorAll(selector) {
        if (selector === ':scope > li > a') return this.children.flatMap(child => child.children);
        if (selector === 'select') return this.children;
        return [];
    }
    before(child) {
        const siblings = this.parentElement.children;
        siblings.splice(siblings.indexOf(this), 0, child);
        child.parentElement = this.parentElement;
    }
    focus() { this.focused = true; }
}

function group(ids, defaultId, modes = false) {
    const wrapper = new Element();
    if (modes) wrapper.setAttribute('data-diagram-modes', '');
    const tabs = wrapper.append(new Element(['tabs']));
    const nav = tabs.append(new Element(['nav']));
    const content = wrapper.append(new Element(['tab-content']));
    const entries = ids.map(id => {
        const li = nav.append(new Element(id === defaultId ? ['default', 'active'] : []));
        const link = li.append(new Element());
        link.setAttribute('href', '#' + id);
        link.dataset = { nameMode: id.includes('Logical') ? 'logical' : 'physical',
            detailMode: id.includes('Full') ? 'full' : 'compact' };
        return { link, panel: content.append(new Element([], id)) };
    });
    return { wrapper, tabs, nav, content, entries };
}

function initialize(groups, hash = '', searchInputs = []) {
    const location = { hash };
    const listeners = {};
    const modeControls = [];
    runInNewContext(script, {
        location,
        window: { addEventListener(type, listener) { listeners[type] = listener; } },
        document: {
            querySelectorAll(selector) { return selector === '.tabs' ? groups.map(g => g.tabs) : searchInputs; },
            getElementById() { return { content: { firstElementChild: { cloneNode() {
                const controls = new Element();
                for (const [axis, values] of [['name', ['physical', 'logical']], ['detail', ['compact', 'full']]]) {
                    const select = controls.append(new Element());
                    select.dataset.modeAxis = axis;
                    select.options = values.map(value => ({ value }));
                }
                modeControls.push(controls);
                return controls;
            } } } }; }
        }
    });
    return { location, listeners, modeControls, navigate(hash) { location.hash = hash; listeners.hashchange(); } };
}

const key = value => ({ key: value, preventDefault() { this.prevented = true; } });
const click = extra => ({ button: 0, preventDefault() { this.prevented = true; }, ...extra });

test('works without jQuery: deep links reveal nested parents and hash changes preserve mode', () => {
    const outer = group(['AllRelationships', 'Viewpoint_受注'], 'AllRelationships');
    const inner = group(['Compact', 'LogicalCompact', 'Full', 'LogicalFull'], 'Full', true);
    outer.entries[0].panel.append(inner.wrapper);
    const state = initialize([outer, inner], '#LogicalCompact');
    assert.equal(outer.entries[0].panel.hidden, false);
    assert.equal(inner.entries[1].panel.hidden, false);
    assert.equal(inner.entries[2].panel.hidden, true);
    const [names, details] = state.modeControls[0].children;
    assert.equal(names.value, 'logical');
    assert.equal(details.value, 'compact');
    assert.equal(inner.nav.hidden, true);
    state.navigate('#Viewpoint_%E5%8F%97%E6%B3%A8');
    assert.equal(outer.entries[0].panel.hidden, true);
    assert.equal(outer.entries[1].panel.hidden, false);
    state.navigate('#AllRelationships');
    assert.equal(inner.entries[1].panel.hidden, false);
    state.navigate('#Full');
    assert.equal(names.value, 'physical');
    assert.equal(details.value, 'full');
    state.navigate('#%invalid');
    assert.equal(inner.entries[2].panel.hidden, false);
    state.navigate('');
    assert.equal(inner.entries[2].panel.hidden, false);
});

test('two independent axes retain all modes and disable unavailable choices', () => {
    const full = group(['Compact', 'LogicalCompact', 'Full', 'LogicalFull'], 'Full', true);
    const state = initialize([full]);
    const [names, details] = state.modeControls[0].children;
    names.value = 'logical';
    names.listeners.change();
    assert.equal(state.location.hash, 'LogicalFull');
    assert.equal(full.entries[3].panel.hidden, false);
    details.value = 'compact';
    details.listeners.change();
    assert.equal(state.location.hash, 'LogicalCompact');
    const onlyPhysical = group(['Compact', 'Full'], 'Full', true);
    const limited = initialize([onlyPhysical]);
    assert.equal(limited.modeControls[0].children[0].disabled, true);
    assert.equal(limited.modeControls[0].children[0].options[1].disabled, true);
    assert.equal(limited.modeControls[0].children[1].disabled, false);
    const detail = group(['Compact', 'LogicalCompact'], 'Compact', true);
    const detailState = initialize([detail]);
    assert.equal(detailState.modeControls[0].children[1].disabled, true);
    assert.equal(detailState.modeControls[0].children[1].options[1].disabled, true);
});

test('tabs support arrows, Home, End, Space, ARIA selection and ordinary link modifiers', () => {
    const g = group(['Base', 'Relationships', 'DDL'], 'Base');
    const state = initialize([g]);
    assert.equal(g.nav.attributes.role, 'tablist');
    assert.equal(g.entries[0].link.attributes['aria-selected'], 'true');
    assert.equal(g.entries[1].link.tabIndex, -1);
    g.entries[0].link.listeners.keydown(key('ArrowLeft'));
    assert.equal(g.entries[2].panel.hidden, false);
    assert.equal(g.entries[2].link.focused, true);
    assert.equal(state.location.hash, 'DDL');
    g.entries[2].link.listeners.keydown(key('Home'));
    assert.equal(g.entries[0].panel.hidden, false);
    g.entries[0].link.listeners.keydown(key('End'));
    assert.equal(g.entries[2].panel.hidden, false);
    g.entries[1].link.listeners.keydown(key(' '));
    assert.equal(g.entries[1].panel.hidden, false);
    const modified = click({ ctrlKey: true });
    g.entries[0].link.listeners.click(modified);
    assert.equal(modified.prevented, undefined);
    assert.equal(g.entries[1].panel.hidden, false);
    const normal = click();
    g.entries[0].link.listeners.click(normal);
    assert.equal(normal.prevented, true);
    assert.equal(g.entries[0].panel.hidden, false);
});

test('menus linking to other pages remain ordinary links', () => {
    const g = group(['Base'], 'Base');
    g.entries[0].link.setAttribute('href', 'tables.html');
    initialize([g]);
    assert.equal(g.nav.attributes.role, undefined);
    assert.equal(g.entries[0].link.attributes.role, undefined);
    assert.equal(g.entries[0].link.listeners.click, undefined);
});

test('supports tab content nested directly inside the tab container', () => {
    const g = group(['Base', 'DDL'], 'Base');
    g.wrapper.children.splice(g.wrapper.children.indexOf(g.content), 1);
    g.tabs.append(g.content);
    initialize([g], '#DDL');
    assert.equal(g.entries[1].panel.hidden, false);
    assert.equal(g.entries[0].panel.hidden, true);
});

test('basic table filtering works offline and leaves unrelated inputs alone', () => {
    const rows = [{ textContent: 'ORDERS 受注' }, { textContent: 'CUSTOMERS 顧客' }];
    const input = new Element();
    input.closest = () => ({ querySelector: () => ({ querySelectorAll: () => rows }) });
    const unrelated = new Element();
    unrelated.closest = () => null;
    initialize([], '', [input, unrelated]);
    input.value = 'orders';
    input.listeners.input();
    assert.equal(rows[0].hidden, false);
    assert.equal(rows[1].hidden, true);
    input.value = '顧客';
    input.listeners.input();
    assert.equal(rows[1].hidden, false);
    input.value = '';
    input.listeners.input();
    assert.equal(rows[0].hidden, false);
    assert.equal(rows[1].hidden, false);
    assert.equal(unrelated.listeners.input, undefined);
});
