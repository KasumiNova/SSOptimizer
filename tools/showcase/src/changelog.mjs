/**
 * 展示页和发行说明共用二级标题划分版本。正文保留原始 Markdown 给 GitHub，
 * 展示页只渲染摘要和分类文本，避免在论坛内嵌入文档中的 HTML 或链接。
 * @param {string} markdown
 */
export function parseChangelog(markdown) {
  const sections = markdown
    .replace(/\r\n?/g, '\n')
    .split(/^##\s+/m)
    .slice(1);
  const seen = new Set();
  const releases = [];
  for (const section of sections) {
    const [heading, ...lines] = section.trim().split('\n');
    if (heading === '未发布') continue;
    const match = /^(v\d+\.\d+\.\d+(?:[-.][\w.-]+)?) - (\d{4}-\d\d-\d\d)$/.exec(heading);
    if (!match) throw new Error(`CHANGELOG.md 版本标题格式有误「${heading}」`);
    const [, tag, date] = match;
    if (seen.has(tag)) throw new Error(`CHANGELOG.md 重复版本 ${tag}`);
    seen.add(tag);
    const day = new Date(date);
    if (isNaN(day.getTime()) || day.toISOString().slice(0, 10) !== date)
      throw new Error(`CHANGELOG.md ${tag} 发布日期无效「${date}」`);
    const body = lines.join('\n').trim();
    const [title, ...items] = body
      .split('\n')
      .map((line) => line.trim())
      .filter(Boolean);
    if (!title || title.startsWith('- ') || !items.length)
      throw new Error(`CHANGELOG.md ${tag} 需要一行摘要和至少一项更新`);
    const changes = items.map((line) => {
      const item = /^- \*\*([^*]+)\*\*\s+(.+)$/.exec(line);
      if (!item) throw new Error(`CHANGELOG.md ${tag} 更新条目格式有误「${line}」`);
      return { area: item[1], text: item[2] };
    });
    releases.push({ tag, date, title, changes, body });
  }
  if (!releases.length) throw new Error('CHANGELOG.md 缺少已发布版本');
  return releases;
}
