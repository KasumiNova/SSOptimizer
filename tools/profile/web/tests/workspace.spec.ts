import { expect, test, type Page } from '@playwright/test';

const button = (p: Page, name: string) => p.getByRole('button', { name, exact: true });
async function advanced(page: Page, name: string) {
  await button(page, '高级选项').click();
  await page.getByRole('menuitem', { name, exact: true }).click();
}
async function expandAll(page: Page) {
  await button(page, '折叠全部').click();
  await button(page, '展开全部').click();
}
test.beforeEach(async ({ page }) => {
  await page.goto('./');
  await button(page, '查看交互示例').click();
  await expect(page.locator('.tree-head')).toBeVisible();
});

test('search keeps ancestors and lets users inspect callers and undo focus', async ({ page }) => {
  const search = page.getByRole('textbox', { name: '搜索' });
  await page.keyboard.press('/');
  await expect(search).toBeFocused();
  await search.fill('selectTarget');
  await expect(page.locator('.tree-row').filter({ hasText: 'AppDriver.run' })).toBeVisible();
  const method = page.locator('.method').filter({ hasText: 'selectTarget' });
  await method.click({ button: 'right' });
  await page.getByRole('menuitem', { name: '方法详情' }).click();
  await expect(page.getByRole('dialog')).toContainText('combat_ai');
  await button(page, '查调用者').click();
  await expect(page.locator('.tree-scroll .method').first()).toContainText('selectTarget');
  await expect(button(page, '调用方向')).toContainText('反向调用');
  await button(page, '回退选区').click();
  await expect(button(page, '调用方向')).toContainText('正向调用');
  await expect(page.locator('.tree-scroll .method').first()).toContainText('StarfarerLauncher');
});

test('range selection updates execution shares, compares within a recording and resets', async ({
  page,
}) => {
  const header = page.locator('.tree-row').filter({ hasText: 'CombatEngine.advance' }).locator('.cost');
  const initial = await header.innerText();
  const plot = (await page.locator('.plot').boundingBox())!;
  await page.mouse.move(plot.x + plot.width * 0.6, plot.y + 24);
  await page.mouse.down();
  await page.mouse.move(plot.x + plot.width * 0.35, plot.y + 25);
  await page.mouse.up();
  await expect(page.locator('.selection')).toBeVisible();
  await expect(header).toBeVisible();
  await expect(header).not.toHaveText(initial);
  await advanced(page, '录制对比');
  await expect(page.locator('tbody tr').first()).toBeVisible();
  await button(page, '交换').click();
  await expect(page.getByText('选区 → 整份')).toBeVisible();
  await button(page, '回退选区').click();
  await expect(header).toHaveText(initial, { useInnerText: true });
});

test('a single selected frame spans all five overview curves without artificial spikes', async ({
  page,
}) => {
  await page.locator('.plot').click();
  await expect(page.locator('.selection')).toBeVisible();
  const curves = page.locator('.metric > svg path[stroke]');
  await expect(curves).toHaveCount(5);
  await expect
    .poll(() =>
      curves.evaluateAll((paths) =>
        paths.map((path) => {
          const line = path as SVGPathElement;
          return [line.getBBox().height, line.getTotalLength()];
        }),
      ),
    )
    .toEqual(Array(5).fill([0, 100]));
});

test('slow frame to call path, timeline frame picker, and diagnostics', async ({ page }) => {
  await button(page, '帧分析').click();
  await page.locator('tbody button').nth(2).click();
  await expect(page.locator('.neighbors button[aria-pressed=true] small')).toHaveText(
    await page.locator('tbody button').nth(2).innerText(),
  );
  await expect(page.locator('.frame-tree .tree-row').first()).toBeVisible();
  await expect(button(page, '帧分析')).toHaveAttribute('aria-pressed', 'true');
  await page.locator('.frame-tree .method').first().click({ button: 'right' });
  await page.getByRole('menuitem', { name: '深入分析' }).click();
  await expect(page.locator('.frame-tree .trail')).toBeVisible();
  await page.locator('.neighbors button[aria-pressed=false]').first().click();
  await expect(page.locator('.frame-tree .trail')).toHaveCount(0);
  await expect(page.locator('.frame-tree .tree-head')).toBeVisible();
  await expect(page.locator('.selection')).toHaveCount(0);
  await button(page, '等待与提交').click();
  await expect(page.locator('.frame-diagnostics')).toBeVisible();
  await button(page, '聚焦此段').click();
  await expect(page.locator('.selection')).toBeVisible();
  await page.locator('.selection').click();
  await button(page, '帧指标').click();
  await page.getByRole('menuitemradio', { name: '逐帧 FPS' }).click();
  await expect(button(page, '帧指标')).toHaveText('逐帧 FPS');
  await button(page, '时间分段明细').click();
  await button(page, '下一页').click();
  await expect(page.getByRole('spinbutton', { name: '页码' })).toHaveValue('2');
  await page.getByRole('dialog').locator('tbody button').nth(30).click();
  await expect(page.locator('.selection')).toBeVisible();
  await advanced(page, '渲染与等待');
  await expect(page.locator('.wait strong')).toHaveCount(2);
  await advanced(page, '并行与加载');
  await expect(page.locator('.reason .bar')).toHaveCount(2);
  await advanced(page, '火焰图');
  await page.locator('.flame button').first().click();
  await expect(button(page, '清除聚焦')).toBeVisible();
  await advanced(page, '开销归属');
  await expect(page.locator('.attribution').first()).toBeVisible();
  await button(page, '热点方法').click();
  await expect(page.locator('.hotspots .hot-row').first()).toBeVisible();
});

test('invalid import leaves current recording available, mapping and close work', async ({ page }) => {
  await page
    .locator('input[type=file]')
    .first()
    .setInputFiles({
      name: 'bad.jfr',
      mimeType: 'application/octet-stream',
      buffer: Buffer.from('bad'),
    });
  await expect(page.getByRole('alert')).toContainText('CORRUPT_INPUT');
  await button(page, '关闭').click();
  await expect(page.locator('.tree-head')).toBeVisible();
  await button(page, '符号').click();
  await page.getByRole('menuitem', { name: '0.98a-RC8' }).click();
  await expect(button(page, '符号')).toContainText('0.98a-RC8');
  await button(page, '符号').click();
  await page.getByRole('menuitem', { name: '清除映射' }).click();
  await expect(button(page, '符号')).toContainText('符号映射');
  await button(page, '录制').click();
  await page.getByRole('menuitem', { name: '关闭录制' }).click();
  await button(page, '查看交互示例').click();
  await expect(page.locator('.tree-head')).toBeVisible();
});

test('subpath offline reload includes WASM and preferences but no local input', async ({
  page,
  context,
}) => {
  await page.evaluate(async () => {
    await navigator.serviceWorker.ready;
  });
  await button(page, 'English').click();
  await button(page, 'Light mode').click();
  await context.setOffline(true);
  await page.reload();
  await button(page, 'Explore demo').click();
  await expect(page.getByText('Demo', { exact: true })).toBeVisible();
  await expect(page.locator('.tree-head')).toContainText('Execution distribution');
  await expect(button(page, 'Dark mode')).toBeVisible();
  for (const label of ['0.98a-RC8', '0.98.5-RC10']) {
    await button(page, 'Symbols').click();
    await page.getByRole('menuitem', { name: label }).click();
    await expect(button(page, 'Symbols')).toContainText(label);
    await expect(page.locator('.tree-head')).toBeVisible();
  }
  await expect(page.getByRole('alert')).toHaveCount(0);
});

test('small-screen navigation stays reachable and motion can be disabled', async ({ page }) => {
  await page.emulateMedia({ reducedMotion: 'reduce' });
  for (const width of [320, 390, 768, 1280]) {
    await page.setViewportSize({ width, height: 820 });
    await button(page, '帧分析').click();
    await expect(page.locator('.neighbors')).toBeVisible();
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(width);
    const rects = await page
      .locator('nav button')
      .evaluateAll((buttons) => buttons.map((b) => b.getBoundingClientRect().toJSON()));
    expect(rects.every((r, i) => i === 0 || r.left >= rects[i - 1].right)).toBe(true);
    await button(page, '调用树').click();
    await expect(page.locator('.tree-head')).toBeVisible();
    expect(
      await page.locator('.analysis').evaluate((el) => el.getAnimations({ subtree: true }).length),
    ).toBe(0);
  }
});

test('thread, event units and keyboard navigation', async ({ page }) => {
  await button(page, '线程').click();
  await page.getByRole('button', { name: '渲染线程', exact: true }).click();
  await expect(page.locator('.tree-scroll .method').first()).toContainText('RenderQueueImpl');
  await expect(page.locator('.tree-row .cost').first()).toHaveText('100.00%');
  await expect(page.locator('.tree-scroll .method').last()).toContainText('glFenceSync');
  await button(page, '线程').click();
  await page.getByRole('button', { name: '全部线程' }).click();
  await button(page, '开销类型').click();
  await page.getByRole('menuitemradio', { name: '对象分配' }).click();
  await expect(page.locator('.tree-row .total').first()).toContainText('MiB');
  await button(page, '调用树').focus();
  await page.keyboard.press('ArrowRight');
  await page.keyboard.press('Enter');
  await expect(button(page, '热点方法')).toHaveAttribute('aria-pressed', 'true');
  await button(page, '热点方法').focus();
  await page.keyboard.press('End');
  await page.keyboard.press('ArrowDown');
  await expect(page.getByRole('menuitem', { name: '火焰图' })).toBeFocused();
  await page.keyboard.press('Enter');
  await expect(button(page, '高级选项')).toContainText('火焰图');
});

test('narrow method details preserve row weights and flame keyboard actions', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 });
  await expandAll(page);
  const row = page.locator('.tree-row').filter({ hasText: 'selectTarget' }).first();
  const weight = await row.locator('.self').textContent();
  const share = await row.locator('.cost').innerText();
  await row.locator('.method').press('Shift+F10');
  await page.getByRole('menuitem', { name: '方法详情' }).click();
  const sheet = page.getByRole('dialog');
  await expect(sheet).toContainText('当前调用路径');
  await expect(sheet).toContainText(weight!);
  await expect(sheet).toContainText(share);
  await page.keyboard.press('Escape');
  await expect(row.locator('.method')).toBeFocused();
  await advanced(page, '火焰图');
  const block = page.locator('.flame button').first();
  await block.focus();
  await page.keyboard.press('i');
  await expect(sheet).toContainText('StarfarerLauncher');
  await page.keyboard.press('Escape');
  await expect(block).toBeFocused();
});

test('row-wide toggle, exact paths, ancestor navigation and pinned roots', async ({ page }) => {
  const first = page.locator('.tree-row .method').first();
  const row = (s: string) => page.locator('.tree-row .method').filter({ hasText: s }).first();
  const action = async (s: string, name: string) => {
    await row(s).click({ button: 'right' });
    await page.getByRole('menuitem', { name, exact: true }).click();
  };
  await first.click({ position: { x: 700, y: 10 } });
  await expect(first).toHaveAttribute('aria-expanded', 'false');
  await first.press('ArrowRight');
  await expect(row('AppDriver.run')).toBeVisible();
  await row('CombatEngine.advance').click();
  await action('FleetAI.advance', '深入分析');
  await expect(first).toContainText('FleetAI.advance');
  const steps = page.locator('.trail button');
  await expect(steps).toHaveCount(4);
  await steps.nth(1).click();
  await expect(first).toContainText('AppDriver.run');
  await action('CombatEngine.advance', '固定为分析根');
  await button(page, '全部路径').click();
  await page.locator('.thread-row button').filter({ hasText: 'SSOptimizer-Render' }).click();
  await action('RenderQueueImpl.run', '固定为分析根');
  await expect(page.locator('.pins>span')).toHaveCount(2);
  await button(page, '帧分析').click();
  await button(page, '调用树').click();
  await page.locator('.pins [aria-pressed]').first().click();
  await expect(first).toContainText('CombatEngine.advance');
  await expect(steps).toHaveCount(3);
  await page.locator('.pins [aria-label]').first().click();
  await expect(page.locator('.pins>span')).toHaveCount(1);
});

test('narrow breadcrumbs expose every ancestor and restore the selected prefix', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 });
  await expandAll(page);
  await page.locator('.tree-row').filter({ hasText: 'selectTarget' }).locator('.row-options').click();
  await page.getByRole('menuitem', { name: '深入分析' }).click();
  await button(page, '跳到上级方法').click();
  await page.getByRole('menuitem', { name: /AppDriver.run/ }).click();
  await expect(page.locator('.trail button')).toHaveCount(2);
  await expect(page.locator('.tree-row .method').first()).toContainText('AppDriver.run');
  await expandAll(page);
  await expect(page.locator('.tree-row .method').filter({ hasText: 'selectTarget' })).toBeVisible();
});

test('hotspot callers and attributed paths retain global time shares', async ({ page }) => {
  await button(page, '热点方法').click();
  const entry = page.locator('.hot-entry').filter({ hasText: 'selectTarget' }).first();
  const share = await entry.locator('.cost').first().innerText();
  await entry.locator('.hot-row .method').click();
  await expect(entry.locator('.upstream .method').first()).toContainText('FleetAI.advance');
  await expect(entry.locator('.upstream .cost').first()).toHaveText(share);
  await entry.locator('.upstream .row-options').first().click();
  await page.getByRole('menuitem', { name: '深入分析' }).click();
  await expect(button(page, '调用方向')).toContainText('反向调用');
  await expect(page.locator('.trail button')).toHaveCount(2);
  await expect(page.locator('.tree-row .cost').first()).toHaveText(share);
  await advanced(page, '开销归属');
  await page.locator('.attribution').filter({ hasText: 'combat_ai' }).first().click();
  await expect(page.locator('.group-link')).toContainText('combat_ai');
  await expandAll(page);
  await expect(
    page.locator('.tree-row').filter({ hasText: 'selectTarget' }).locator('.cost'),
  ).toHaveText(share);
  await page
    .locator('.tree-row .method')
    .filter({ hasText: 'FleetAI.advance' })
    .click({ button: 'right' });
  await page.getByRole('menuitem', { name: '固定为分析根' }).click();
  await button(page, '全部路径').click();
  await page.locator('.pins [aria-pressed]').first().click();
  await expect(page.locator('.group-link')).toContainText('combat_ai');
  await expect(page.locator('.tree-row .method').first()).toContainText('FleetAI.advance');
});

test('timeline reads frame time and phases, with separate legend hit areas', async ({ page }) => {
  await expect(button(page, '帧指标')).toHaveText('逐帧耗时');
  await page.locator('.plot').hover();
  const tooltip = page.locator('.readout');
  await expect(tooltip).toContainText('ms');
  await expect(tooltip).toContainText('60.0%');
  await expect(tooltip).toContainText('30.0%');
  await expect(page.locator('.frame-axis .axis-right')).toHaveCount(3);
  await button(page, 'FPS 趋势').click();
  await expect(page.locator('.frame-axis .axis-right')).toHaveCount(0);
  await button(page, 'FPS 趋势').click();
  await button(page, '趋势窗口').click();
  await page.getByRole('menuitemradio', { name: '100 ms', exact: true }).click();
  await expect(page.getByRole('menu')).toBeHidden();
  await page.locator('.plot').hover();
  await expect(tooltip).toContainText('100 ms');
  await expect(tooltip).toContainText('30.0 个百分点');
  for (const width of [1440, 768, 390, 320]) {
    await page.setViewportSize({ width, height: 950 });
    expect(
      await page.locator('.legends button').evaluateAll((buttons) =>
        buttons.every((b) => {
          const r = b.getBoundingClientRect();
          return (
            [...b.children].every((c) => {
              const box = c.getBoundingClientRect();
              return box.left >= r.left && box.right <= r.right;
            }) && b.contains(document.elementFromPoint(r.right - 3, r.top + r.height / 2))
          );
        }),
      ),
    ).toBeTruthy();
  }
  await button(page, '录制').click();
  const item = page.getByRole('menuitem', { name: '关闭录制' });
  expect(
    await item.evaluate(
      (b) => b.querySelector('svg')!.getBoundingClientRect().left - b.getBoundingClientRect().left,
    ),
  ).toBeLessThan(16);
});

test('missing browser storage does not block opening the workspace', async ({ page }) => {
  await page.addInitScript(() => {
    Object.defineProperty(window, 'localStorage', {
      get() {
        throw new DOMException('Access denied', 'SecurityError');
      },
    });
  });
  await page.reload();
  await button(page, '查看交互示例').click();
  await expect(page.locator('.tree-head')).toBeVisible();
  await button(page, 'English').click();
  await expect(button(page, 'Open JFR')).toBeEnabled();
});

const combatFile = process.env.PROFILE_COMBAT_JFR;
const olderFile = process.env.PROFILE_LEGACY_JFR;
if (combatFile && olderFile) {
  test('local JFR pair: drill into a slow frame, compare and inspect missing frame data', async ({
    page,
  }) => {
    test.setTimeout(90000);
    const input = page.locator('input[type=file]').first();
    await input.setInputFiles(combatFile);
    await expect(page.locator('.demo')).toHaveCount(0, { timeout: 30000 });
    await button(page, '帧分析').click();
    await expect(page.locator('.neighbors')).toBeVisible();
    await expect(page.locator('.frame-tree .tree-row').first()).toBeVisible();
    await expect(button(page, '帧分析')).toHaveAttribute('aria-pressed', 'true');
    await expect(page.locator('.tree-head')).toBeVisible();
    await advanced(page, '录制对比');
    await input.setInputFiles(olderFile);
    await expect(page.getByText('整份 → 整份')).toBeVisible({ timeout: 30000 });
    await expect(page.locator('tbody tr').first()).toBeVisible();
    await button(page, '帧分析').click();
    await expect(page.locator('.content .empty')).toBeVisible();
    await expect(page.getByRole('alert')).toHaveCount(0);
  });
}

const asyncFile = process.env.PROFILE_ASYNC_JFR;
if (asyncFile) {
  test('async-profiler native stubs retain their Java callers', async ({ page }) => {
    test.setTimeout(90000);
    await page.locator('input[type=file]').first().setInputFiles(asyncFile);
    await expect(page.locator('.demo')).toHaveCount(0, { timeout: 30000 });
    await button(page, '热点方法').click();
    await page.getByRole('textbox', { name: '搜索' }).fill('itable stub');
    const stub = page.locator('.hot-row').filter({ hasText: 'itable stub' }).first();
    await expect(stub.locator('.symbol')).toHaveText('itable stub');
    await expect(stub.locator('.frame-tag')).toHaveText('JVM Stub');
    await stub.locator('.method').click();
    await expect(page.locator('.upstream .method').first()).toContainText('()');
    await expect(page.getByRole('alert')).toHaveCount(0);
  });
}

test('hover paints one full-width branch and stops before its sibling', async ({ page }) => {
  const method = (name: string) => page.locator('.tree-row').filter({ hasText: name }).first();
  const parent = method('CombatEngine.advance');
  const next = method('CombatEngine.render');
  const bounds = () =>
    parent.evaluate((row) => {
      const group = row.nextElementSibling!;
      const line = row.getBoundingClientRect();
      const area = group.getBoundingClientRect();
      return {
        sameWidth: line.left === area.left && line.right === area.right,
        contiguous: line.bottom === area.top,
        bottom: area.bottom,
        fill: getComputedStyle(group).backgroundColor,
        line: getComputedStyle(row).backgroundColor,
        border: getComputedStyle(group).backgroundImage,
      };
    });
  await parent.locator('.method').click();
  await parent.hover();
  const lit = await bounds();
  expect(lit.sameWidth && lit.contiguous).toBeTruthy();
  expect(lit.fill).toBe(lit.line);
  expect(lit.border).toContain('linear-gradient');
  expect(lit.bottom).toBe((await next.boundingBox())!.y);
  await method('FleetAI.advance').hover();
  const idle = await bounds();
  expect(idle.fill).not.toBe(lit.fill);
  expect(idle.border).not.toBe(lit.border);
  await expect(method('FleetAI.advance')).toHaveCSS('background-color', lit.fill);
});

test('scroll moves overview continuously and clicking pinned thread and method returns to their rows', async ({
  page,
}) => {
  await page.emulateMedia({ reducedMotion: 'reduce' });
  await page.setViewportSize({ width: 1050, height: 530 });
  await expandAll(page);
  const main = page.locator('main');
  const tree = page.locator('.tree-scroll');
  const scrollTop = () => main.evaluate((el) => el.scrollTop);
  const distance = await main.evaluate((el) => el.scrollHeight - el.clientHeight);
  const head = (await page.locator('header').boundingBox())!;
  await page.mouse.move(240, 495);
  await page.mouse.wheel(0, 90);
  await expect.poll(scrollTop).toBe(90);
  expect(await tree.evaluate((el) => el.scrollTop)).toBe(0);
  await page.mouse.wheel(0, distance - 90 + 44);
  await expect.poll(scrollTop).toBe(distance);
  expect((await page.locator('.analysis').boundingBox())!.y).toBe(head.height);
  const pinned = page.locator('[data-dock]');
  await expect(pinned).toHaveCount(3);
  await expect(pinned.first()).toHaveClass(/thread-row/);
  const oldSize = await page.locator('.tree-row').count();
  const original = await pinned.last().locator('.symbol').textContent();
  await pinned.last().locator('.method').click();
  const node = page.locator('.method').filter({ hasText: original! }).first();
  await expect(node).toHaveAttribute('aria-expanded', 'true');
  expect(await tree.evaluate((el) => el.scrollTop)).toBeLessThan(44);
  await tree.evaluate((el) => (el.scrollTop = 66));
  await pinned.first().locator('.thread-button').click();
  await expect.poll(() => tree.evaluate((el) => el.scrollTop)).toBe(0);
  await expect(page.locator('.tree-row')).toHaveCount(oldSize);
  await page.mouse.wheel(0, -distance);
  await expect.poll(scrollTop).toBe(0);
});

test('compact default tree, share positions, method origin and recording details', async ({ page }) => {
  await expect(page.locator('.tree-row')).toHaveCount(4);
  const fork = page.locator('.method').filter({ hasText: 'CombatEngine.advance' });
  await expect(fork).toHaveAttribute('aria-expanded', 'false');
  const shareFirst = () =>
    fork.evaluate(
      (el) =>
        el.querySelector('.cost')!.getBoundingClientRect().left <
        el.querySelector('.symbol')!.getBoundingClientRect().left,
    );
  expect(await shareFirst()).toBe(true);
  const prefix = await fork.evaluate((el) => {
    const arrow = el.querySelector('.twist')!.getBoundingClientRect();
    const badge = el.querySelector('.cost')!.getBoundingClientRect();
    const name = el.querySelector('.symbol')!.getBoundingClientRect();
    return { afterArrow: badge.left >= arrow.right, gap: name.left - badge.right };
  });
  expect(prefix.afterArrow).toBeTruthy();
  expect(prefix.gap).toBeGreaterThanOrEqual(0);
  expect(prefix.gap).toBeLessThan(8);
  await button(page, '显示设置').click();
  await page.getByRole('checkbox', { name: '占比放在方法末尾' }).check();
  expect(await shareFirst()).toBe(false);
  await page.getByRole('textbox', { name: '搜索' }).fill('Vanguard Tactics');
  await expect(page.locator('.tree-row .mod-tag')).toHaveText('Vanguard Tactics');
  await page.locator('.tree-row .mod-tag').click({ button: 'right' });
  await page.getByRole('menuitem', { name: '方法详情' }).click();
  await expect(page.getByRole('dialog')).toContainText('Vanguard Tactics');
  await page.keyboard.press('Escape');
  await button(page, '录制详情').click();
  await expect(page.getByRole('dialog')).toBeVisible();
});

test('short results scroll the overview out and back without a focus switch', async ({ page }) => {
  await page.setViewportSize({ width: 1440, height: 950 });
  const top = () => page.locator('main').evaluate((el) => el.scrollTop);
  await page.mouse.move(250, 750);
  await page.mouse.wheel(0, 120);
  await expect.poll(top).toBe(120);
  await page.mouse.wheel(0, -120);
  await expect.poll(top).toBe(0);
});

test('thread pools combine identical stacks, and individual pins stay scoped across views', async ({
  page,
}) => {
  const merge = page.getByRole('checkbox', { name: '合并线程池' });
  const threads = page.locator('.thread-row');
  const pool = threads.filter({ hasText: 'Stride' });
  const worker = (id: number) =>
    page.locator('.tree-body > .call-scope').filter({
      has: page.locator('.thread-row').filter({ hasText: 'Stride-' + id }),
    });
  const shares = page.locator('.tree-row .cost');
  await expect(merge).toBeChecked();
  await expect(threads).toHaveCount(3);
  await expect(pool).toContainText('2 个线程');
  await expect(pool).toHaveAttribute('title', /Stride-1.*\nStride-2/);
  const combined = parseFloat(await pool.locator('.cost').innerText());
  await pool.locator('button').press('ArrowLeft');
  await expect(page.locator('.method').filter({ hasText: 'drainSlot' })).toHaveCount(0);
  await pool.locator('button').press('ArrowRight');
  await expect(page.locator('.method').filter({ hasText: 'drainSlot' })).toHaveCount(1);
  await merge.uncheck();
  await expect(threads).toHaveCount(4);
  const amounts = await pool.locator('.cost').allInnerTexts();
  expect(Math.abs(amounts.reduce((sum, text) => sum + parseFloat(text), 0) - combined)).toBeLessThan(
    0.016,
  );
  for (const id of [1, 2]) {
    const weight = await worker(id).locator('.thread-row .cost').innerText();
    await worker(id).locator('.thread-button').press('ArrowRight');
    await worker(id)
      .locator('.method')
      .filter({ hasText: 'WeaponAI.advance' })
      .click({ button: 'right' });
    await page.getByRole('menuitem', { name: '固定为分析根' }).click();
    await expect(page.locator('.thread-context')).toContainText('Stride-' + id);
    await expect(shares.first()).toHaveText(weight);
    await button(page, '全部路径').click();
  }
  await expect(page.locator('.pins>span')).toHaveCount(2);
  const weight = await worker(1).locator('.thread-row .cost').innerText();
  await page.locator('.pins [aria-pressed]').first().click();
  await page.locator('.method').first().click({ button: 'right' });
  await page.getByRole('menuitem', { name: '查调用者' }).click();
  await expect(page.locator('.method').last()).toContainText('drainSlot');
  await expect(shares.last()).toHaveText(weight);
  await advanced(page, '火焰图');
  await expect(page.locator('.flame button').last()).toHaveAttribute('title', new RegExp(weight));
  await button(page, '调用树').click();
  await expect(shares.first()).toHaveText(weight);
});

test('thread role, member search and single-thread views have distinct scopes', async ({ page }) => {
  const search = page.getByRole('textbox', { name: '搜索' });
  const threads = page.locator('.thread-row');
  await search.fill('Stride-2');
  await expect(threads).toHaveCount(1);
  await expect(threads).toContainText('2 个线程');
  await expect(page.locator('.method').first()).toContainText('drainSlot');
  await search.clear();
  await button(page, '线程').click();
  await page.getByRole('button', { name: '工作线程', exact: true }).click();
  await expect(threads.locator('.cost')).toHaveText('100.00%');
  await page.locator('.tree-head').getByRole('checkbox', { name: '合并线程池' }).uncheck();
  await expect(threads).toHaveCount(2);
  await button(page, '调用方向').click();
  await page.getByRole('menuitemradio', { name: '反向调用' }).click();
  await expect(page.locator('.tree-row').first()).toContainText('WeaponAI.advance');
  await expect(threads).toHaveCount(2);
  await button(page, '线程').click();
  await page.getByRole('option', { name: /Stride-1/ }).click();
  await expect(page.locator('.tree-row .cost').first()).toHaveText('100.00%');
  await expect(threads).toHaveCount(0);
});

const indexedFile = process.env.PROFILE_MOD_JFR;
if (indexedFile) {
  test('SSO JFR automatically identifies methods and frame costs from recorded class origins', async ({
    page,
  }) => {
    await page.locator('input[type=file]').first().setInputFiles(indexedFile);
    await expect(page.locator('.demo')).toHaveCount(0, { timeout: 40000 });
    await button(page, '录制详情').click();
    await expect(page.getByRole('dialog')).toContainText(/[1-9]\d* 个模组 · [1-9]\d* 个匹配类/);
    await page.keyboard.press('Escape');
    await button(page, '帧分析').click();
    await expandAll(page);
    await expect(page.locator('.frame-tree .mod-tag').first()).toBeVisible();
    await advanced(page, '开销归属');
    await expect(
      page
        .locator('.columns section')
        .last()
        .locator('.attribution')
        .filter({ hasNotText: '未归属' })
        .first(),
    ).toBeVisible();
  });
}

test('the overview animates wheel movement in both directions before handing off to a long tree', async ({
  page,
}) => {
  await page.emulateMedia({ reducedMotion: 'no-preference' });
  await page.setViewportSize({ width: 1050, height: 560 });
  await expandAll(page);
  const main = page.locator('main');
  await main.evaluate((el) => {
    el.addEventListener('scroll', () => {
      if (el.scrollTop > 0 && el.scrollTop < 140) el.dataset.intermediate = 'yes';
    });
  });
  await page.mouse.move(240, 500);
  for (const delta of [140, -140]) {
    await main.evaluate((el) => delete el.dataset.intermediate);
    await page.mouse.wheel(0, delta);
    await expect(main).toHaveAttribute('data-intermediate', 'yes');
    await expect.poll(() => main.evaluate((el) => el.scrollTop)).toBe(delta > 0 ? 140 : 0);
  }
  const distance = await main.evaluate((el) => el.scrollHeight - el.clientHeight);
  await page.mouse.wheel(0, distance + 49);
  await expect.poll(() => page.locator('.tree-scroll').evaluate((el) => el.scrollTop)).toBe(49);
});

const chainFile = process.env.PROFILE_CHAIN_JFR;
if (chainFile) {
  test('a compact path preserves every original method when focused and expanded', async ({ page }) => {
    await page.locator('input[type=file]').first().setInputFiles(chainFile);
    await expect(page.locator('.demo')).toHaveCount(0, { timeout: 40000 });
    const chain = page.locator('.chain').first();
    const count = parseInt(await chain.innerText());
    const next = page.locator('.method').nth(1);
    const end = await next.locator('.symbol').first().getAttribute('title');
    await next.click({ button: 'right' });
    await page.getByRole('menuitem', { name: '深入分析' }).click();
    await expect(page.locator('.trail button')).toHaveCount(count + 1);
    await expect(page.locator('.method').first().locator('.symbol').first()).toHaveAttribute(
      'title',
      end!,
    );
    await button(page, '全部路径').click();
    await chain.click();
    await expect(page.locator('.method').nth(count).locator('.symbol').first()).toHaveAttribute(
      'title',
      end!,
    );
  });
}

test('switching cost source preserves matching branches and a focused method', async ({ page }) => {
  const sources = button(page, '开销类型');
  const change = async (name: string) => {
    await sources.click();
    await page.getByRole('menuitemradio', { name, exact: true }).click();
  };
  const row = page.locator('.tree-row .method').filter({ hasText: 'CombatEngine.render' });
  await row.click();
  await expect(row).toHaveAttribute('aria-expanded', 'true');
  await change('对象分配');
  await expect(page.locator('.tree-row .total').first()).toContainText('MiB');
  await change('执行分布');
  await expect(row).toHaveAttribute('aria-expanded', 'true');
  await row.click({ button: 'right' });
  await page.getByRole('menuitem', { name: '深入分析' }).click();
  await expect(page.locator('.trail')).toContainText('CombatEngine.render');
  await change('对象分配');
  await expect(page.locator('.trail')).toContainText('CombatEngine.render');
  await expect(page.locator('.tree-row .cost').first()).toHaveText('100.00%');
});

test('the trace target is the runtime method with its JVM descriptor', async ({ page, context }) => {
  await context.grantPermissions(['clipboard-read', 'clipboard-write']);
  const row = page.locator('.tree-row .method').filter({ hasText: 'CombatEngine.render' });
  await row.click({ button: 'right' });
  await page.getByRole('menuitem', { name: '复制追踪目标' }).click();
  await expect
    .poll(() => page.evaluate(() => navigator.clipboard.readText()))
    .toBe('com.fs.starfarer.combat.CombatEngine.render()V');
});

const syncFile = process.env.PROFILE_SYNC_JFR;
if (syncFile) {
  test('joint CPU and Wall capture exposes independent stack, wait and utilization views', async ({
    page,
  }) => {
    await page.locator('input[type=file]').first().setInputFiles(syncFile);
    const sources = button(page, '开销类型');
    await expect(sources).toContainText('CPU 耗时', { timeout: 30000 });
    await expect(page.locator('.thread-row .total').first()).toContainText('ms');
    await expect(page.locator('.timeline .legend').first()).toContainText('CPU 耗时');
    await sources.click();
    await page.getByRole('menuitemradio', { name: /Wall/ }).click();
    await expect(page.locator('.timeline .legend').first()).toContainText('Wall');
    await expect(page.locator('.thread-row .total').first()).toContainText('ms');
    await sources.click();
    await page.getByRole('menuitemradio', { name: '线程停放' }).click();
    const parked = page.locator('.thread-row').first();
    await expect(parked.locator('.total')).toContainText('ms');
    const thread = await parked.locator('.symbol').innerText();
    await advanced(page, '渲染与等待');
    await page.locator('.utilization summary').click();
    const activity = page.locator('.utilization tr').filter({ hasText: thread }).first();
    await activity.getByRole('button', { name: /Wall/ }).click();
    await expect(button(page, '线程')).toContainText(thread);
    await expect(sources).toContainText('Wall');
    await advanced(page, '渲染与等待');
    await expect(page.locator('.wait .states').first()).toContainText('%');
    await expect(page.locator('.wait').first()).toContainText('总等待时间');
    await expect(page.getByRole('alert')).toHaveCount(0);
  });
}

const traceFile = process.env.PROFILE_TRACE_JFR;
if (traceFile) {
  test('method tracing hotspots report observed calls and latency percentiles', async ({ page }) => {
    await page.locator('input[type=file]').first().setInputFiles(traceFile);
    await expect(page.locator('.demo')).toHaveCount(0, { timeout: 30000 });
    await button(page, '开销类型').click();
    await page.getByRole('menuitemradio', { name: '方法追踪' }).click();
    await button(page, '热点方法').click();
    const stats = page.locator('.hot-row .trace-stats').first();
    await expect(stats.locator('span')).toHaveText([/[1-9]/, /ms/, /ms/]);
    await stats.click({ button: 'right' });
    await page.getByRole('menuitem', { name: '方法详情' }).click();
    await expect(page.getByRole('dialog')).toContainText('P99');
  });
}

const eventsFile = process.env.PROFILE_EVENTS_JFR;
if (eventsFile) {
  test('event-only recording opens frame diagnostics without a sampling tree', async ({ page }) => {
    await page.locator('input[type=file]').first().setInputFiles(eventsFile);
    await expect(button(page, '帧分析')).toHaveAttribute('aria-pressed', 'true', { timeout: 30000 });
    await expect(page.locator('.neighbors')).toBeVisible();
    await expect(button(page, '等待与提交')).toHaveAttribute('aria-pressed', 'true');
    await expect(page.locator('.frame-diagnostics .span-row').first()).toBeVisible();
    await expect(page.getByRole('alert')).toHaveCount(0);
  });
}

const fastFile = process.env.PROFILE_FAST_JFR;
if (fastFile) {
  test('high frequency metadata distinguishes actual CPU engine and separate Wall period', async ({
    page,
  }) => {
    test.setTimeout(90000);
    await page.locator('input[type=file]').first().setInputFiles(fastFile);
    await expect(page.locator('.demo')).toHaveCount(0, { timeout: 60000 });
    await button(page, '录制详情').click();
    await expect(page.getByRole('dialog')).toContainText('perf_events · 100 µs');
    await expect(page.getByRole('dialog')).toContainText(/Wall.*10(\.0+)? ms/);
  });
}

test('timeline context menu clears only time and undo restores the selection', async ({ page }) => {
  await button(page, '线程').click();
  await page.getByRole('button', { name: '渲染线程', exact: true }).click();
  const plot = page.locator('.timeline .plot');
  await plot.click({ position: { x: 40, y: 12 } });
  const chip = page.locator('.timeline .selection');
  await expect(chip).toBeVisible();
  const range = await chip.innerText();
  await plot.click({ button: 'right' });
  await expect(chip).toHaveCount(0);
  await expect(button(page, '线程')).toContainText('渲染线程');
  await page.locator('.timeline').getByRole('button', { name: '回退选区' }).click();
  await expect(chip).toHaveText(range, { useInnerText: true });
  await chip.click();
  await expect(chip).toHaveCount(0);
});

test('cost badges size to four digits, extend on demand and reveal local self cost', async ({
  page,
}) => {
  await expandAll(page);
  const badge = page.locator('.tree-row').filter({ hasText: 'selectTarget' }).first().locator('.cost');
  await expect(badge.locator('i')).toBeVisible();
  await badge.hover();
  await expect(page.locator('.self-hint')).toContainText('占本节点 100.00%');
  await expect(page.locator('.self-hint')).toContainText('自身');
  const ordinary = await badge.evaluate((el) => el.getBoundingClientRect().width);
  await button(page, '线程').click();
  await page.getByRole('button', { name: '渲染线程', exact: true }).click();
  const total = page.locator('.tree-row .cost').first();
  await expect(total).toHaveText('100.00%');
  expect(await total.evaluate((el) => el.getBoundingClientRect().width)).toBeGreaterThan(ordinary);
});

test('pool picker scopes the full analysis, splits members and keeps the scope on return', async ({
  page,
}) => {
  const trigger = button(page, '线程');
  const picker = page.locator('.thread-picker');
  const merge = picker.getByRole('checkbox', { name: '合并线程池' });
  const pool = picker.getByRole('option', { name: /Stride.*2/ });
  await trigger.click();
  await expect(merge).toBeChecked();
  await expect(pool).toHaveCount(1);
  await merge.uncheck();
  await expect(picker.getByRole('option', { name: /Stride-/ })).toHaveCount(2);
  await merge.check();
  await pool.click();
  await expect(trigger).toContainText('Stride · 2 个线程');
  await expect(page.locator('.thread-row')).toHaveCount(1);
  await expect(page.locator('.thread-row .cost')).toHaveText('100.00%');
  await page.locator('.tree-head .pool-toggle input').uncheck();
  await expect(page.locator('.thread-row')).toHaveCount(2);
  await button(page, '热点方法').click();
  await expect(page.locator('.hot-row').first()).toContainText('WeaponAI');
  await trigger.click();
  await merge.check();
  await expect(picker.getByRole('option', { selected: true })).toContainText('Stride');
  await picker.getByRole('combobox').fill('stride-1');
  await picker.getByRole('option').click();
  await expect(trigger).toContainText('Stride-1');
  await button(page, '回退选区').click();
  await expect(trigger).toContainText('Stride · 2 个线程');
  await advanced(page, '渲染与等待');
  await expect(page.locator('.wait .threads').first()).toContainText('Stride · 2 个线程');
});
