import { readFileSync } from 'node:fs';
import { parseChangelog } from './src/changelog.mjs';

const tag = process.argv[2];
if (!tag) throw new Error('请指定发行标签，例如 node tools/showcase/release-notes.mjs v0.9.8');
const source = readFileSync(new URL('../../CHANGELOG.md', import.meta.url), 'utf8');
const release = parseChangelog(source).find((entry) => entry.tag === tag);
if (release) {
  process.stdout.write(release.body + '\n');
} else {
  console.error(`CHANGELOG.md 没有 ${tag} 的更新记录`);
  process.exitCode = 2;
}
