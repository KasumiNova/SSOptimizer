import markdown from '../../../CHANGELOG.md?raw';
import { parseChangelog } from './changelog.mjs';

export const releases = parseChangelog(markdown);
export const latestIndex = releases.findIndex(({ tag }) => !tag.includes('-'));
if (latestIndex < 0) throw new Error('CHANGELOG.md 缺少正式发行版');
export const latestTag = releases[latestIndex].tag;
