import { expect, test } from '@playwright/test';

test.beforeEach(async ({ page }) => {
  await page.goto('./');
  await page.getByRole('button', { name: '查看交互示例' }).click();
  await expect(page.locator('.sys-res')).toBeVisible();
});

test('memory separates committed capacity, maximum and post-GC readings within the selection', async ({
  page,
}) => {
  const panel = page.locator('.sys-res');
  const memory = panel.getByRole('button', { name: '内存明细' });
  const trends = panel.getByRole('button', { name: '资源趋势' });
  await trends.click();
  const legend = panel.locator('.sys-legend').first();
  await legend.click();
  await memory.click();
  const heap = panel.locator('.sys-total').filter({ hasText: 'JVM 堆' });
  const lastGc = heap.locator('.sys-gc');
  await expect(lastGc).toContainText('最近一次 GC 后');
  const initial = await lastGc.innerText();
  const tracks = await heap
    .locator('.sys-track')
    .first()
    .locator('i')
    .evaluateAll((ns) => ns.map((n) => (n as HTMLElement).offsetWidth));
  expect(tracks[0]).toBeGreaterThan(tracks[1]);
  expect(tracks[1]).toBeGreaterThan(0);
  const eden = panel.getByRole('article').filter({ hasText: 'G1 Eden Space' });
  await expect(eden.locator('.sys-gc b')).toHaveText('0 B');
  await expect(eden.locator('.sys-cap-head')).toContainText('占已提交');
  await expect(panel.locator('.sys-total').filter({ hasText: 'JVM 非堆' })).toContainText('占已提交');
  await trends.click();
  await expect(legend).toHaveAttribute('aria-pressed', 'false');
  const plot = (await panel.locator('.sys-plot').last().boundingBox())!;
  await page.mouse.move(plot.x + plot.width * 0.46, plot.y + 30);
  await expect(panel.locator('.sys-readout')).toContainText('堆已提交');
  await page.mouse.down();
  await page.mouse.move(plot.x + plot.width * 0.08, plot.y + 30);
  await page.mouse.up();
  await expect(page.locator('.selection')).toBeVisible();
  await memory.click();
  await expect(lastGc).toContainText('最近一次 GC 后');
  await expect(lastGc).not.toHaveText(initial, { useInnerText: true });
  await page.locator('.selection').click();
  await expect(lastGc).toHaveText(initial, { useInnerText: true });
});

test('hardware metadata stays visible and the resource panel fits narrow screens', async ({ page }) => {
  const panel = page.locator('.sys-res');
  for (const width of [1920, 1024, 390, 320]) {
    await page.setViewportSize({ width, height: 850 });
    const head = panel.locator('.sys-res-head');
    await expect(head).toContainText('物理内存');
    await expect(head).toContainText('堆上限');
    expect(
      await head.evaluate((el) => {
        const box = el.getBoundingClientRect();
        return [...el.querySelectorAll('.sys-res-meta span')].every((span) => {
          const rect = span.getBoundingClientRect();
          return (
            rect.top >= box.top &&
            rect.bottom <= box.bottom &&
            rect.left >= box.left &&
            rect.right <= box.right &&
            span.scrollHeight <= span.clientHeight
          );
        });
      }),
    ).toBe(true);
    for (const name of ['资源趋势', '内存明细']) {
      await panel.getByRole('button', { name }).click();
      expect(await panel.evaluate((el) => el.scrollWidth <= el.clientWidth)).toBe(true);
    }
  }
  const last = panel.getByRole('article').last();
  await last.scrollIntoViewIfNeeded();
  await expect(last).toBeInViewport();
});

test('environment reveals device, JVM, telemetry and searchable mod sources independently', async ({
  page,
}) => {
  const panel = page.locator('.sys-res');
  for (const width of [1440, 320]) {
    await page.setViewportSize({ width, height: 900 });
    for (const [name, value] of [
      ['设备', '7800X3D'],
      ['JVM 参数', '-Xmx8g'],
      ['遥测', 'jdk.CPULoad'],
      ['模组', 'Vanguard Tactics'],
    ]) {
      await panel.getByRole('button', { name }).click();
      await expect(panel.locator('.sys-body')).toContainText(value);
      expect(await panel.evaluate((el) => el.scrollWidth <= el.clientWidth)).toBe(true);
    }
    const search = panel.getByRole('searchbox');
    await search.fill('missing');
    await expect(panel).toContainText('没有匹配的模组');
    await search.fill('VANGUARD.JAR');
    await expect(panel.locator('tbody tr')).toContainText('demo_vanguard');
    await panel.getByRole('button', { name: '环境信息' }).click();
  }
});
