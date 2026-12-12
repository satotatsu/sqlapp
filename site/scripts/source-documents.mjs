import fs from 'node:fs';
import path from 'node:path';

// Keep staging and translation validation on the same source inventory.
// Module pages written for contributors and AI agents stay on GitHub only:
// links to them from published pages are rewritten to GitHub links.
const INTERNAL_MODULE_PAGES = new Set(['AGENTS.md', 'CLAUDE.md', 'ENHANCEMENT_STATUS.md', 'INTEGRATION_TESTS.md']);
const INTERNAL_MODULES = new Set(['sqlapp-core-dialect-test']);
export function sourceDocuments(repo) {
  const walk = dir => fs.readdirSync(dir, { withFileTypes: true }).flatMap(entry =>
    entry.isDirectory() ? walk(path.join(dir, entry.name)) : [path.join(dir, entry.name)]);
  const sources = walk(path.join(repo, 'docs')).filter(file => file.endsWith('.md'));
  for (const entry of fs.readdirSync(repo, { withFileTypes: true })) {
    if (entry.isDirectory() && entry.name.startsWith('sqlapp-') && !INTERNAL_MODULES.has(entry.name)) {
      for (const name of fs.readdirSync(path.join(repo, entry.name)).filter(file => file.endsWith('.md') && !INTERNAL_MODULE_PAGES.has(file))) {
        sources.push(path.join(repo, entry.name, name));
      }
    }
  }
  for (const name of ['README.md', 'README.ja.md', 'CONTRIBUTING.md', 'LICENSE.md']) {
    const file = path.join(repo, name);
    if (fs.existsSync(file)) sources.push(file);
  }
  return sources;
}
