import { once } from 'node:events';
import { readFileSync } from 'node:fs';
import { createServer } from 'node:http';
import type { AddressInfo } from 'node:net';
import { expect, test } from '@playwright/test';
import { parseChangelog } from '../src/changelog.mjs';
import { download, repository } from '../src/links';
import bench from '../src/data/bench.json' with { type: 'json' };
import frames from '../src/data/frames.json' with { type: 'json' };
import mods from '../src/data/mods.json' with { type: 'json' };
import traces from '../src/data/traces.json' with { type: 'json' };

test.afterEach(async ({ page }) => {
  expect(await page.pageErrors()).toEqual([]);
});

test('首屏只取本地轻量资源，完整横评首次打开才下载', async ({ page, baseURL }) => {
  const assets: string[] = [];
  const errors: string[] = [];
  page.on('response', (res) => {
    assets.push(res.url());
    if (res.status() >= 400) errors.push(res.url());
  });
  await page.goto('./');
  await expect(page.locator('.sky.ready')).toBeVisible();
  await expect(page.locator('h1')).toHaveText('SSOptimizer');
  await expect(page.locator('.device')).toHaveCount(bench.devices.length);
  await expect(page.locator('.device').first()).toContainText('4.81×');
  await expect(page.locator('.device').last()).toContainText('4.97×');
  const report = () => assets.filter((url) => /\/Report\.[\w-]+\.js$/.test(url));
  expect(report()).toHaveLength(0);
  const images = await page.evaluate(() => Array.from(document.images, (img) => img.naturalWidth));
  expect(images).toEqual([64]);
  await page.getByRole('link', { name: '完整横评', exact: true }).click();
  await expect(page.getByRole('dialog')).toBeVisible();
  await expect(page.getByRole('slider', { name: /指定时刻/ })).toBeVisible();
  expect(report()).toHaveLength(1);
  expect(assets.filter((url) => !url.startsWith(baseURL!))).toEqual([]);
  expect(errors).toEqual([]);
});

test('切换同机对照组时，倍率、基线曲线和战斗推进速度来自同一方案', async ({ page }) => {
  await page.goto('./#bench');
  const devices = page.locator('.device');
  const references = page.locator('.legend [data-against]:visible');
  const ratios = page.locator('.reading [data-against]:visible');
  await expect(ratios).toHaveText(['4.81×', '4.97×']);
  await expect(references).toHaveText([/无优化.*20.7 FPS/, /无优化.*15.3 FPS/]);
  await page.locator('.switch label').last().click();
  await expect(ratios).toHaveText(['2.86×', '3.13×']);
  await expect(references).toHaveText([/CT.*34.8 FPS/, /CT.*24.4 FPS/]);
  await expect(page.locator('svg.preview path[data-against]:visible')).toHaveCount(2);
  await expect(devices.nth(1).locator('.advance [data-against]:visible')).toContainText('81.2%');
  await page.getByRole('radio', { name: '最快的其他方案' }).press('ArrowLeft');
  await expect(ratios).toHaveText(['4.81×', '4.97×']);
  await expect(page.locator('svg.preview path[data-against]:visible')).toHaveCount(2);
});

test('动效可暂停，放大后星体按新尺寸绘制，静止模式也能看见四幅插画', async ({ page }) => {
  await page.setViewportSize({ width: 1012, height: 856 });
  await page.goto('./');
  const sky = page.locator('.sky.ready');
  const planet = sky.locator('.planet');
  await expect(sky).toBeVisible();
  const width = () => planet.evaluate((c: HTMLCanvasElement) => c.width);
  const original = await width();
  expect(original).toBeGreaterThanOrEqual(960);
  await page.getByRole('button', { name: '播放动效' }).click();
  await expect.poll(() => sky.evaluate((el) => el.style.transform)).not.toBe('');
  await page.getByRole('button', { name: '暂停动效' }).click();
  const stopped = await sky.evaluate((el) => el.style.transform);
  await page.setViewportSize({ width: 1560, height: 940 });
  await expect.poll(width).toBeGreaterThan(original);
  expect(await sky.evaluate((el) => el.style.transform)).toEqual(stopped);
  await page.getByRole('link', { name: '核心功能' }).click();
  const options = page.locator('.choices details');
  const scenes = page.locator('.illustration .scene');
  for (const i of [1, 2, 3, 0]) {
    await options.nth(i).locator('summary').click();
    await expect(options.nth(i).locator('p')).toBeVisible();
    await expect(page.locator('.choices details[open]')).toHaveCount(1);
    await expect(scenes.nth(i)).toHaveCSS('opacity', '1');
    await expect(scenes.nth((i + 3) % 4)).toHaveCSS('opacity', '0');
  }
});

test('曲线读数支持悬停、固定、键盘、回到均值和独立缩放', async ({ page }) => {
  await page.goto('./#full');
  const slider = page.getByRole('slider', { name: /指定时刻/ });
  const sso = page.locator('.series button').first();
  const max = page.locator('.grid-line span').first();
  await expect(sso.locator('b')).toHaveText('99.5');
  const initial = Number(await max.textContent());
  await slider.hover();
  await expect(page.locator('.plot-title')).toContainText('单击固定');
  await slider.click();
  await page.mouse.move(1, 1);
  const reset = page.getByRole('button', { name: /回到均值/ });
  await expect(reset).toContainText('137.5 秒');
  await slider.press('Home');
  await slider.press('ArrowRight');
  await expect(reset).toContainText('0.5 秒');
  const first = traces[1].sso_bc[1] / bench.window;
  await expect(sso.locator('b')).toHaveText(first.toFixed(1));
  await reset.click();
  await expect(sso.locator('b')).toHaveText('99.5');
  await sso.click();
  expect(Number(await max.textContent())).toBeLessThan(initial);
  const buttons = page.locator('.series button');
  for (let i = 1; i < (await buttons.count()) - 1; i++) await buttons.nth(i).click();
  await expect(buttons.last()).toBeDisabled();
  await page.getByRole('button', { name: '重置图表' }).click();
  await expect(page.locator('.series [aria-pressed=true]')).toHaveCount(6);
});

test('设备、慢帧与资源切换正常，关闭回到打开位置', async ({ page }) => {
  await page.goto('./#bench');
  await expect(page.locator('#bench')).toBeInViewport();
  const position = await page.evaluate(() => window.scrollY);
  await page.locator('.device').nth(1).click();
  await expect(page).toHaveURL(/#full-rx-7600-xt$/);
  await expect(page.locator('.device-picker')).toContainText('i9-13900HX (Q1HY)');
  await expect(page.locator('.series button')).toHaveCount(6);
  await page.getByRole('button', { name: '慢帧与帧耗时' }).click();
  await expect(page.getByRole('table')).toContainText('0.1% Low');
  await page.getByRole('button', { name: '内存与启动' }).click();
  await expect(page.locator('.explanation')).toContainText('后台执行');
  await page.getByRole('button', { name: 'RX 7900 XT' }).click();
  await expect(page).toHaveURL(/#full$/);
  await expect(page.locator('.device-picker')).toContainText('Ryzen 9 9950X');
  await expect(page.locator('.series button')).toHaveCount(6);
  await page.keyboard.press('Escape');
  await expect(page.getByRole('dialog')).not.toBeVisible();
  await expect(page).toHaveURL(/#bench$/);
  await expect.poll(() => page.evaluate(() => window.scrollY)).toBeCloseTo(position, 0);
});

test('双平台对照、Java 21 备注和模组清单可分享与检索', async ({ page }) => {
  await page.goto('./#compare');
  const rows = page.locator('.comparison').first();
  await expect(rows.locator('tfoot tr').first().locator('td')).toHaveText(['2.86×', '3.13×']);
  await expect(rows.locator('tfoot tr').last().locator('td')).toHaveText(['4.81×', '4.97×']);
  await page.getByLabel('战斗表现指标').selectOption({ label: '战斗推进速度' });
  await expect(rows.locator('tr.optimized td')).toHaveText(['99.9%', '99.9%']);
  await page.getByLabel('启动与资源开销指标').selectOption({ label: '首次等待' });
  await expect(page.getByRole('table', { name: '跨设备首次等待' })).toContainText('24.31');
  await page.getByRole('button', { name: '测试条件与模组' }).click();
  await expect(page).toHaveURL(/#mods$/);
  await expect(page.locator('.conditions')).toContainText('Java 21.0.13.1');
  const lists = page.locator('.mod-list');
  await expect(lists.first().locator('code')).toHaveText(mods.excluded.map((item) => item.id));
  await expect(lists.last().locator('li')).toHaveCount(bench.mods);
  const search = page.getByRole('searchbox');
  await search.fill('PaTchlib');
  await expect(lists.last().locator('code')).toHaveText(['patchlib']);
  await search.fill('没有这样的模组');
  await page.getByRole('button', { name: '清除搜索' }).click();
  await expect(lists.last().locator('li')).toHaveCount(bench.mods);
  await page.getByRole('button', { name: '关闭横评' }).click();
  await expect(page).toHaveURL(/#bench$/);
  await expect(page.locator('#bench')).toBeInViewport();
});

test('移动导航、帧定位、系统安装步骤和常见问题', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 });
  await page.goto('./');
  const open = page.getByRole('button', { name: '打开导航' });
  await open.click();
  await expect(page.getByRole('navigation')).toBeVisible();
  await page.keyboard.press('Escape');
  await expect(open).toBeFocused();
  await open.click();
  await page.getByRole('link', { name: '帧分析', exact: true }).click();
  await expect(page.locator('#profile')).toBeInViewport();
  await expect(page.getByRole('navigation')).not.toBeVisible();
  const slider = page.getByRole('slider', { name: /示例帧/ });
  await slider.press('Home');
  await expect(page.locator('.sample-readout strong')).toHaveText(String(frames.first));
  await page.getByRole('button', { name: '定位最慢帧' }).click();
  await expect(page.locator('.sample-readout b')).toHaveText(
    Math.max(...frames.times).toFixed(2) + ' ms',
  );
  await expect(page.locator('.tree')).toContainText('launch-ssoptimizer.bat');
  await page.locator('.systems label').last().click();
  await expect(page.getByRole('radio', { name: 'Linux x64' })).toBeChecked();
  await expect(page.getByText('./launch-ssoptimizer.sh')).toBeVisible();
  await expect(page.locator('.tree strong:visible')).toHaveText('launch-ssoptimizer.sh');
  await page.locator('.questions summary').first().click();
  await expect(page.getByText('launcher-*.log')).toBeVisible();
  await page.getByRole('link', { name: '返回顶部' }).click();
  await expect(page.locator('h1')).toBeInViewport();
});

test('独立页显示下载和发行版入口，嵌入时保留站内内容', async ({ page, baseURL }) => {
  await page.goto('./');
  for (const name of ['下载最新版', '前往 GitHub 下载', 'GitHub 发行版']) {
    const link = page.getByRole('link', { name, exact: true });
    await expect(link).toBeVisible();
    await expect(link).toHaveAttribute(
      'href',
      name === 'GitHub 发行版' ? repository + '/releases' : download,
    );
  }
  const primary = await page
    .locator('.actions a')
    .first()
    .evaluate((el) => getComputedStyle(el).backgroundImage);
  expect(primary).toContain('linear-gradient');
  await page.setContent(`<iframe src="${baseURL}"></iframe><iframe sandbox src="${baseURL}"></iframe>`);
  for (const iframe of await page.locator('iframe').all()) {
    const frame = iframe.contentFrame();
    const guide = frame.locator('.actions a[href="#install"]');
    await expect(guide).toBeVisible();
    await expect(guide).toHaveCSS('background-image', primary);
    await expect(frame.locator('a[href*="/releases"]')).toHaveCount(0);
  }
});

test('论坛内嵌屏蔽外链下载，安装指南与横评仍可在帖子内使用', async ({ page, baseURL }) => {
  const host = createServer((_req, res) => {
    res.setHeader('Content-Type', 'text/html; charset=utf-8');
    res.end(
      '<!doctype html><iframe title="SSOptimizer" width="1012" height="786" sandbox="allow-scripts allow-same-origin allow-popups allow-popups-to-escape-sandbox allow-forms allow-downloads" src="' +
        baseURL +
        '"></iframe>',
    );
  });
  host.listen(0, '127.0.0.1');
  await once(host, 'listening');
  const outer = 'http://127.0.0.1:' + (host.address() as AddressInfo).port + '/post';
  try {
    await page.goto(outer);
    const frame = page.frameLocator('iframe');
    await expect(frame.locator('.sky.ready')).toBeVisible();
    await expect(frame.locator('a[href*="/releases"]')).toHaveCount(0);
    await frame
      .locator('.actions')
      .getByRole('link', { name: /更新日志/ })
      .click();
    await expect(frame.locator('#changelog')).toBeInViewport();
    await expect(frame.locator('#changelog details[open]').locator('dd').first()).toBeVisible();
    await frame.locator('.actions').getByRole('link', { name: '安装指南' }).click();
    await expect(frame.locator('#install')).toBeInViewport();
    await frame.locator('.systems label').last().click();
    await expect(frame.locator('.tree strong:visible')).toHaveText('launch-ssoptimizer.sh');
    await frame.getByRole('link', { name: '性能实测' }).click();
    await frame.getByRole('link', { name: '完整横评', exact: true }).click();
    await expect(frame.locator('.plot')).toBeVisible();
    await frame.getByRole('button', { name: '关闭横评' }).click();
    await expect(frame.getByRole('dialog')).not.toBeVisible();
    await expect(page).toHaveURL(outer);
    await expect(frame.locator('#bench')).toBeInViewport();
  } finally {
    host.close();
  }
});

test('更新日志支持键盘展开、版本直达及收起历史', async ({ page }) => {
  const releases = parseChangelog(readFileSync('../../CHANGELOG.md', 'utf8'));
  const stable = releases.find(({ tag }) => !tag.includes('-'))!;
  const oldest = releases.at(-1)!;
  await page.goto('./');
  const shortcut = page.locator('.actions').getByRole('link', { name: /更新日志/ });
  await expect(shortcut).toContainText(stable.tag);
  await shortcut.click();
  await expect(page).toHaveURL(/#changelog$/);
  const section = page.locator('#changelog');
  await expect(section).toBeInViewport();
  const entries = section.locator('details');
  const current = entries.filter({ has: page.getByText('最新', { exact: true }) });
  await expect(current.locator('.version')).toContainText(stable.tag);
  await current.locator('summary').click();
  await expect(current.locator('dl')).toBeHidden();
  await shortcut.click();
  await expect(current.locator('dl')).toBeVisible();
  await expect(current.locator('.subject')).toHaveText(stable.title);
  await expect(current.locator('time')).toHaveAttribute('datetime', stable.date);
  await expect(current.locator('dd')).toHaveText(stable.changes.map((change) => change.text));
  const more = section.getByRole('button', { name: /查看更早/ });
  await more.press('Enter');
  await expect(entries.last()).toBeVisible();
  await entries.last().locator('summary').press('Space');
  await entries
    .last()
    .getByRole('link', { name: oldest.tag + ' 版本链接' })
    .click();
  await page.reload();
  await expect(entries.last()).toBeInViewport();
  await expect(entries.last().locator('dd')).toHaveText(oldest.changes.map((change) => change.text));
  await section.getByRole('button', { name: '收起历史版本' }).click();
  await expect(entries.last()).toBeHidden();
  await expect(more).toBeInViewport();
  await expect(page).toHaveURL(/#changelog$/);
});

test('目录在各宽度下保持单行，手机可从菜单打开更新日志', async ({ page }) => {
  await page.goto('./');
  await page.evaluate(() => document.fonts.ready);
  for (const width of [1191, 1081, 1012, 1001, 881, 390, 320]) {
    await page.setViewportSize({ width, height: 844 });
    const nav = page.getByRole('navigation');
    if (!(await nav.isVisible())) await page.getByRole('button', { name: '打开导航' }).click();
    const link = nav.getByRole('link', { name: '更新日志' });
    await expect(link).toBeVisible();
    expect(await page.evaluate(() => document.body.scrollWidth)).toBeLessThanOrEqual(width);
    expect(
      await nav.locator('a').evaluateAll((items) =>
        items.every((item) => {
          const range = document.createRange();
          range.selectNodeContents(item);
          return range.getClientRects().length === 1;
        }),
      ),
    ).toBe(true);
    await link.click();
    await expect(page.locator('#changelog')).toBeInViewport();
  }
});

test('最窄手机、平板与论坛宽度的主页面及横评内容均无横向溢出', async ({ page }) => {
  for (const width of [320, 390, 768, 1012]) {
    await page.setViewportSize({ width, height: 820 });
    await page.goto('./');
    await page.evaluate(() => document.fonts.ready);
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(width);
    await page.locator('.device').first().click();
    for (const tab of ['实测曲线', '双平台对照', '测试条件与模组']) {
      await page.getByRole('button', { name: tab }).click();
      const content = page.locator('#report .content');
      await expect(content.locator('section').first()).toBeVisible();
      const wide = await content.evaluate((el) =>
        [el, ...el.querySelectorAll('.series button,.comparison,.matrix')]
          .filter((box) => box.scrollWidth > box.clientWidth + 1)
          .map((box) => [box.className, box.clientWidth, box.scrollWidth]),
      );
      expect(wide, width + ' ' + tab).toEqual([]);
    }
    await page.getByRole('button', { name: '关闭横评' }).click();
    await expect(page.getByRole('dialog')).not.toBeVisible();
  }
});

test.describe('触屏图表', () => {
  test.use({ hasTouch: true, viewport: { width: 390, height: 844 } });
  test('点击位置与曲线时刻、柱状图帧号一致', async ({ page }) => {
    await page.goto('./#full');
    const plot = page.locator('.plot input');
    await expect(plot).toBeVisible();
    const box = (await plot.boundingBox())!;
    for (const proportion of [0.1, 0.94]) {
      const x = Math.round(box.x + box.width * proportion);
      await page.touchscreen.tap(x, box.y + 20);
      const point = Math.round(((x - box.x) / box.width) * (traces[1].sso_bc.length - 1));
      await expect(plot).toHaveValue(String(point));
    }
    await page.getByRole('button', { name: '关闭横评' }).click();
    const timeline = page.locator('.timeline');
    await timeline.scrollIntoViewIfNeeded();
    const bars = (await timeline.boundingBox())!;
    for (const i of [2, 18, 72]) {
      const x = Math.round(bars.x + (bars.width * (i + 0.5)) / frames.times.length);
      await page.touchscreen.tap(x, bars.y + 20);
      await expect(page.locator('.sample-readout strong')).toHaveText(String(frames.first + i));
    }
  });
});
