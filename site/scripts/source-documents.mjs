import fs from 'node:fs';
import path from 'node:path';

// Keep staging and translation validation on the same source inventory.
export function sourceDocuments(repo) {
  const walk = dir => fs.readdirSync(dir, { withFileTypes: true }).flatMap(entry =>
    entry.isDirectory() ? walk(path.join(dir, entry.name)) : [path.join(dir, entry.name)]);
  const sources = walk(path.join(repo, 'docs')).filter(file => file.endsWith('.md'));
  for (const entry of fs.readdirSync(repo, { withFileTypes: true })) {
    if (entry.isDirectory() && entry.name.startsWith('sqlapp-')) {
      for (const name of fs.readdirSync(path.join(repo, entry.name)).filter(file => file.endsWith('.md'))) {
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
