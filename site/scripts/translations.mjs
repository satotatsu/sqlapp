import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import { fileURLToPath } from 'node:url';
import { sourceDocuments } from './source-documents.mjs';

const site = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const repo = path.resolve(site, '..');
const manifestPath = path.join(site, 'translations/manifest.json');
const manifest = fs.existsSync(manifestPath) ? JSON.parse(fs.readFileSync(manifestPath, 'utf8')) : {};
const hash = text => crypto.createHash('sha256').update(text.replaceAll('\r\n', '\n')).digest('hex');
export const codeBlocks = text => [...text.matchAll(/^(`{3,}|~{3,})([^\n]*)\n([\s\S]*?)^\1\s*$/gm)].map(m => m[2] + '\n' + m[3]);
export function identifiers(text) {
  const prose = text.replace(/^(`{3,}|~{3,})[^\n]*\n[\s\S]*?^\1\s*$/gm, '');
  const values = [];
  // Inline code can cross a soft line break and can use multiple backticks.
  // Match delimiter runs exactly; a closing delimiter is not another opener.
  for (let offset = 0; offset < prose.length;) {
    if (prose[offset] !== '`') { offset++; continue; }
    let start = offset;
    while (prose[offset] === '`') offset++;
    const width = offset - start;
    const contentStart = offset;
    let cursor = offset;
    let closed = false;
    while (cursor < prose.length) {
      if (prose[cursor] !== '`') { cursor++; continue; }
      const closeStart = cursor;
      while (prose[cursor] === '`') cursor++;
      if (cursor - closeStart === width) {
        values.push(prose.slice(contentStart, closeStart));
        offset = cursor;
        closed = true;
        break;
      }
    }
    if (!closed) offset = contentStart;
  }
  return values.sort();
}
export const isModulePage = relative => /^sqlapp-[^/]+\//.test(relative);
if (process.argv[1] === fileURLToPath(import.meta.url)) {
  let errors = 0;
  let missing = 0;
  const accepted = process.argv.includes('--accept');
  for (const source of sourceDocuments(repo)) {
    const relative = path.relative(repo, source).replaceAll('\\', '/');
    const translation = path.join(site, 'translations/ja', relative);
    if (!fs.existsSync(translation)) {
      // Module reference pages may be published as labeled English fallbacks;
      // a module translation that exists must still be current.
      if (isModulePage(relative)) console.log(`UNTRANSLATED (optional) ${relative}`);
      else { console.log(`UNTRANSLATED ${relative}`); missing++; }
      continue;
    }
    const english = fs.readFileSync(source, 'utf8').replaceAll('\r\n', '\n');
    const japanese = fs.readFileSync(translation, 'utf8').replaceAll('\r\n', '\n');
    const codeOK = JSON.stringify(codeBlocks(english)) === JSON.stringify(codeBlocks(japanese));
    const identifiersOK = JSON.stringify(identifiers(english)) === JSON.stringify(identifiers(japanese));
    if (!codeOK || !identifiersOK) { console.error(`CODE/IDENTIFIER DRIFT ${relative}`); errors++; continue; }
    if (accepted) manifest[relative] = hash(english);
    else if (manifest[relative] !== hash(english)) { console.error(`STALE ${relative}`); errors++; }
  }
  if (accepted) fs.writeFileSync(manifestPath, JSON.stringify(manifest, null, 2) + '\n');
  console.log(`Translation report: ${missing} missing, ${errors} stale/invalid. English remains authoritative.`);
  process.exitCode = errors || (missing && process.argv.includes('--strict')) ? 1 : 0;
}
