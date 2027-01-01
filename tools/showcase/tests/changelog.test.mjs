import assert from 'node:assert/strict';
import { test } from 'node:test';
import { parseChangelog } from '../src/changelog.mjs';

const body = '战斗与启动\n\n- **性能** 缩短帧耗时。\n- **修复** 修正加载顺序。';
const version = '## v1.2.30 - 2026-12-31\n\n' + body;
test('分离未发布记录和相近标签，保留发行说明中的 Markdown', () => {
  const source = [
    '# 更新日志',
    '## 未发布\n\n准备中',
    version,
    '## v1.2.3-rc1 - 2026-12-30\n\n' + body,
  ].join('\n\n');
  const releases = parseChangelog(source.replaceAll('\n', '\r\n'));
  assert.deepEqual(
    releases.map((r) => r.tag),
    ['v1.2.30', 'v1.2.3-rc1'],
  );
  assert.deepEqual(releases[0], {
    tag: 'v1.2.30',
    date: '2026-12-31',
    title: '战斗与启动',
    body,
    changes: [
      { area: '性能', text: '缩短帧耗时。' },
      { area: '修复', text: '修正加载顺序。' },
    ],
  });
});
test('拒绝无法唯一定位的版本、错误日期及残缺条目', () => {
  assert.throws(() => parseChangelog(version + '\n' + version), /重复版本/);
  assert.throws(() => parseChangelog(version.replace('12-31', '02-30')), /日期无效/);
  assert.throws(() => parseChangelog('## v1.2 - 2027-01-01'), /标题格式/);
  assert.throws(() => parseChangelog('## v1.2.3 - 2027-01-01\n说明'), /摘要/);
  assert.throws(() => parseChangelog(version + '\n无分类条目'), /条目格式/);
});
