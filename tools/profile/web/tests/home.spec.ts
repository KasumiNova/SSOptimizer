import { expect, test } from '@playwright/test';

test('home introduces the profiler and starts a session only on request', async ({ page }) => {
  await page.goto('./');
  await expect(page.getByRole('heading', { name: 'SSO Profiler' })).toBeVisible();
  await expect(page.getByRole('button', { name: '打开 JFR' })).toBeEnabled();
  await page.getByRole('button', { name: '如何录制 JFR？' }).click();
  await expect(page.getByRole('dialog')).toContainText('停止并导出');
  await page.keyboard.press('Escape');
  expect(page.workers()).toHaveLength(0);
  await page.getByRole('button', { name: '查看交互示例' }).click();
  await expect(page.locator('.tree-head')).toBeVisible();
  await page.getByRole('button', { name: '帧分析' }).click();
  await page.getByRole('button', { name: '返回首页' }).click();
  await page.getByRole('button', { name: '继续分析' }).click();
  await expect(page.getByRole('button', { name: '帧分析' })).toHaveAttribute('aria-pressed', 'true');
  await page.goBack();
  await expect(page.locator('.home')).toBeVisible();
  await page.goForward();
  await expect(page.locator('.demo')).toBeVisible();
  await page.reload();
  await expect(page.getByRole('button', { name: '查看交互示例' })).toBeEnabled();
  await expect(page).toHaveURL(/\/profile\/$/);
});

test('a failed import allows retry from the homepage', async ({ page }) => {
  await page.goto('./');
  const chooser = page.waitForEvent('filechooser');
  await page.getByRole('button', { name: '打开 JFR' }).click();
  await (
    await chooser
  ).setFiles({ name: 'bad.jfr', mimeType: 'application/octet-stream', buffer: Buffer.from('bad') });
  await expect(page.getByRole('alert')).toContainText('CORRUPT_INPUT');
  await page.getByRole('button', { name: '查看交互示例' }).click();
  await expect(page.locator('.tree-head')).toBeVisible();
});

test('home keeps both actions accessible on small screens', async ({ page }) => {
  await page.goto('./');
  for (const locale of ['zh-CN', 'en']) {
    if (locale === 'en') await page.getByRole('button', { name: 'English' }).click();
    for (const width of [320, 390, 760, 768, 1024, 1440]) {
      await page.setViewportSize({ width, height: 720 });
      await expect(page.locator('.home-actions button').last()).toBeInViewport({ ratio: 1 });
      expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(width);
    }
  }
});

const recording = process.env.PROFILE_MOD_JFR;
if (recording) {
  test('open a local JFR directly and return home after closing', async ({ page }) => {
    await page.goto('./');
    await expect(page.getByRole('button', { name: '打开 JFR' })).toBeEnabled();
    const chooser = page.waitForEvent('filechooser');
    await page.keyboard.press('Control+o');
    await (await chooser).setFiles(recording);
    await expect(page.locator('.tree-head')).toBeVisible();
    await page.getByRole('button', { name: '录制', exact: true }).click();
    await page.getByRole('menuitem', { name: '关闭录制' }).click();
    await expect(page.getByRole('button', { name: '查看交互示例' })).toBeVisible();
  });
}
