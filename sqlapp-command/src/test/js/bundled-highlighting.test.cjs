const { test } = require('node:test');
const assert = require('node:assert/strict');
const { readFileSync } = require('node:fs');
const { resolve } = require('node:path');
const { createHash } = require('node:crypto');
const { runInNewContext } = require('node:vm');
const root = resolve(__dirname, '../../main/resources/com/sqlapp/data/db/command/html/assets');

test('bundled asset bytes match recorded checksums and include both full licenses', () => {
    const checksums = readFileSync(resolve(root, 'SOURCES.sha256'), 'utf8');
    let count = 0;
    for (const line of checksums.split('\n')) {
        if (!line || line.startsWith('#')) continue;
        const [, digest, name] = line.match(/^([a-f0-9]{64})  (.+)$/);
        assert.equal(createHash('sha256').update(readFileSync(resolve(root, name))).digest('hex'), digest, name);
        count++;
    }
    assert.equal(count, 12);
    assert.match(readFileSync(resolve(root, 'prism/9000.0.1/LICENSE'), 'utf8'), /Copyright \(c\) 2012 Lea Verou/);
    assert.match(readFileSync(resolve(root, 'highlight.js/11.11.1/LICENSE'), 'utf8'), /BSD 3-Clause/);
});

test('bundled Prism highlights supported source languages without network access', () => {
    const context = { window: {} };
    for (const file of ['prism.min.js', 'components/prism-css-extras.min.js',
        'components/prism-csharp.min.js', 'components/prism-java.min.js',
        'components/prism-javascript.min.js', 'components/prism-sql.min.js']) {
        runInNewContext(readFileSync(resolve(root, 'prism/9000.0.1', file), 'utf8'), context);
    }
    for (const [language, source] of [['sql', 'SELECT id FROM orders'], ['java', 'public class Test {}'],
        ['csharp', 'public class Test {}'], ['javascript', 'var x = 1;'],
        ['markup', '<table>日本語</table>'], ['css', 'body { color: red; }']]) {
        const result = context.Prism.highlight(source, context.Prism.languages[language], language);
        assert.match(result, /<span class="token /, language);
    }
});

test('bundled highlight.js highlights SQL and escapes HTML without network access', () => {
    const context = {};
    runInNewContext(readFileSync(resolve(root, 'highlight.js/11.11.1/highlight.min.js'), 'utf8'), context);
    const result = context.hljs.highlight('SELECT id FROM orders WHERE id < 5', { language: 'sql' }).value;
    assert.match(result, /hljs-keyword/);
    assert.match(result, /&lt;/);
});
