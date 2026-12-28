import { expect, test, type Page } from '@playwright/test';
import type { CallTreeResponse, OpenRecordingInfo } from '../src/types/protocol';

// Enlarge the example at the worker boundary. Keep real thread IDs for the selection queries.
async function openLargeExample(page: Page) {
  await page.addInitScript(() => {
    window.Worker = class extends Worker {
      constructor(url: string | URL, options?: WorkerOptions) {
        super(url, options);
        this.addEventListener('message', ({ data }) => {
          const result: OpenRecordingInfo | CallTreeResponse = data.result;
          if (!result) return;
          if ('summary' in result) {
            const threads = result.summary.threads;
            const render = threads.find((th) => th.role === 'render')!;
            threads.splice(threads.indexOf(render), 1);
            for (let n = threads.length; n < 19999; n++) {
              threads.push({
                ...render,
                role: 'other',
                name:
                  n === 19998 ? '录制线程/' + 'LongName'.repeat(24) : 'Background-' + Math.floor(n / 2),
                javaThreadId: n === 19998 ? '0' : String(n + 100000),
                threadId: 't' + (n + 300000),
                idleNative: n === 19998,
              });
            }
            threads.push(render);
          }
          if ('threadRoots' in result && result.threadRoots?.length) {
            const top = result.threadRoots[0].children[0];
            top.children = Array.from({ length: 1000 }, (_, i) => ({
              ...top,
              method_id: 50000 + i,
              symbol: 'Bench.branch' + i + '()',
              children: [],
              inclusive_weight: top.inclusive_weight / 1000,
              share: top.share / 1000,
            }));
          }
        });
      }
    };
  });
  await page.goto('./');
  await page.getByRole('button', { name: '查看交互示例' }).click();
  await expect(page.locator('.tree-row').first()).toBeVisible();
}

test('large thread selection scrolls, filters by name and both IDs and retains keyboard focus', async ({
  page,
}) => {
  await openLargeExample(page);
  const picker = page.getByRole('button', { name: '线程', exact: true });
  const search = page.getByRole('combobox', { name: '搜索线程' });
  const options = page.getByRole('option');
  await picker.press('ArrowDown');
  await expect(search).toBeFocused();
  await expect(options.first()).toHaveAttribute('aria-setsize', '19999');
  expect(await options.count()).toBeLessThan(25);
  await search.press('End');
  await expect(options.last()).toBeInViewport();
  await expect(options.last()).toContainText('SSOptimizer-Render');
  await search.press('Home');
  await expect(options.first()).toHaveAttribute('aria-posinset', '1');
  const list = page.getByRole('listbox');
  await list.evaluate((el) => (el.scrollTop = el.scrollHeight));
  await expect(options.last()).toHaveAttribute('aria-posinset', '19999');
  await search.fill('BACKGROUND-9011');
  await expect(options).toHaveCount(2);
  await search.fill('#118022');
  await expect(options).toHaveCount(1);
  await expect(options).toContainText('Background-9011');
  await search.fill('t319998');
  await expect(options).toHaveCount(1);
  await expect(options).toContainText('空闲原生阻塞');
  await search.fill('missing-thread');
  await expect(page.getByText('没有匹配的线程')).toBeVisible();
  await search.fill('optimizer-render');
  await search.press('Enter');
  await expect(picker).toBeFocused();
  await expect(picker).toContainText('SSOptimizer-Render');
  await expect(page.locator('.tree-row').first()).toContainText('RenderQueueImpl');
  await page.setViewportSize({ width: 320, height: 700 });
  await picker.click();
  await expect(page.getByRole('option', { selected: true })).toBeInViewport();
  const popup = page.locator('.thread-picker');
  expect(await popup.evaluate((el) => el.scrollWidth - el.clientWidth)).toBe(0);
  await page.keyboard.press('Escape');
  await expect(picker).toBeFocused();
  await page.getByRole('button', { name: '高级选项' }).click();
  await page.getByRole('menuitem', { name: '渲染与等待' }).click();
  const wait = page.locator('.wait .threads').first();
  await wait.click();
  await search.fill('Stride-1');
  await options.first().click();
  await expect(wait).toContainText('Stride-1');
});

test('large subtrees retain their pinned roots, paging and expansion state across viewport changes', async ({
  page,
}) => {
  await openLargeExample(page);
  const list = page.locator('.tree-scroll');
  const scrollToBottom = async () => list.evaluate((el) => (el.scrollTop = el.scrollHeight));
  const more = page.locator('.more-thread');
  await page.locator('main').evaluate((el) => (el.scrollTop = el.scrollHeight));
  await scrollToBottom();
  await expect(more).toBeInViewport();
  await expect(more).toContainText('100 / 1,001');
  await more.click();
  await scrollToBottom();
  await expect(more).toContainText('450 / 1,001');
  expect(await page.locator('.call-line').count()).toBeLessThan(100);
  const height = await list.evaluate((el) => el.scrollHeight);
  await list.evaluate((el) => (el.scrollTop = 220 * 22));
  const branch = page.locator('.method').filter({ hasText: 'Bench.branch225()' });
  await expect(branch).toBeInViewport();
  const pinned = page.locator('[data-dock]');
  await expect(pinned).toHaveCount(2);
  await expect(pinned.first()).toHaveClass(/thread-row/);
  await pinned.last().locator('button').first().click();
  await expect.poll(() => list.evaluate((el) => el.scrollTop)).toBe(0);
  await expect(pinned).toHaveCount(0);
  const top = page.locator('.tree-row .method').first();
  await top.press('ArrowLeft');
  await expect(top).toHaveAttribute('aria-expanded', 'false');
  await top.press('ArrowRight');
  await expect.poll(() => list.evaluate((el) => el.scrollHeight)).toBe(height);
  await page.setViewportSize({ width: 550, height: 750 });
  await page.locator('main').evaluate((el) => (el.scrollTop = el.scrollHeight));
  await scrollToBottom();
  await expect(more).toBeInViewport();
  await expect(more).toContainText('450 / 1,001');
  await page.getByRole('textbox', { name: '搜索' }).fill('branch998');
  await expect(page.locator('.tree-row').last()).toContainText('Bench.branch998()');
});
