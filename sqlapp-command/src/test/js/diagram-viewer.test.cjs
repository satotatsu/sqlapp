// Run with: node --test sqlapp-command/src/test/js/diagram-viewer.test.cjs
const { test } = require('node:test');
const assert = require('node:assert/strict');
const { readFileSync } = require('node:fs');
const { resolve } = require('node:path');
const { runInNewContext } = require('node:vm');

const template = readFileSync(resolve(__dirname,
    '../../main/resources/com/sqlapp/data/db/command/html/incDiagramScript.html'), 'utf8');
const script = template.match(/<script>([\s\S]*)<\/script>/)[1];

function viewer(width = 1000, height = 500, visible = true) {
    const elements = {};
    const controls = {
        querySelector(selector) { return elements[selector] ||= {}; },
        addEventListener(type, listener) { this.click = listener; }
    };
    const frame = {
        style: { width: width + 'px', height: height + 'px' },
        title: 'Relationships', src: 'file:///example/diagrams/orders.svg',
        before() {}
    };
    const nodes = [];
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
                    appendChild() {}, setAttribute() {}
                };
                nodes.push(node);
                return node;
            }
        },
        ResizeObserver: class {
            constructor(callback) { resized = callback; }
            observe() {}
        }
    });
    return {
        frame, nodes, elements, resize: () => resized(),
        action(action) { controls.click({ target: {
            getAttribute() { return action; }
        } }); }
    };
}

test('fits the whole diagram and keeps original SVG links without iframe access', () => {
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
