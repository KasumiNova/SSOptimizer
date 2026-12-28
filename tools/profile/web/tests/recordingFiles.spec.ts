import { expect, test, type Page, type Locator } from '@playwright/test';
import { readFile } from 'node:fs/promises';
import { basename } from 'node:path';
import { zstdCompressSync } from 'node:zlib';

const button = (page: Page, name: string) => page.getByRole('button', { name, exact: true });
const input = (page: Page) => page.locator('input[type=file]').first();
const raw = process.env.PROFILE_ARCHIVE_JFR;
const mimeType = 'application/octet-stream';

test.beforeEach(async ({ page }) => {
  test.setTimeout(90000);
  await page.goto('./');
});

test('compressed inputs are selectable and corrupt recordings leave the example usable', async ({
  page,
}) => {
  await expect(input(page)).toHaveAttribute('accept', /\.jfr\.zst/);
  await expect(input(page)).toHaveAttribute('accept', /\.ssojfr/);
  await button(page, '查看交互示例').click();
  await button(page, '录制详情').click();
  await expect(page.getByRole('dialog')).toContainText('合成事件');
  await expect(button(page, '导出原始 JFR')).toHaveCount(0);
  await page.keyboard.press('Escape');
  for (const name of ['broken.jfr.zst', 'broken.ssojfr']) {
    await input(page).setInputFiles({ name, mimeType, buffer: Buffer.from('bad') });
    await expect(page.getByRole('alert')).toContainText('CORRUPT_INPUT');
    await expect(page.locator('.demo')).toBeVisible();
    await button(page, '关闭').click();
  }
});

test('Zstandard decoding rejects oversized JFR chunks before allocating them', async ({ page }) => {
  const header = Buffer.alloc(68);
  header.write('FLR');
  header.writeUInt16BE(2, 4);
  header.writeBigUInt64BE(256n * 1024n * 1024n + 1n, 8);
  await input(page).setInputFiles({
    name: 'oversize.jfr.zst',
    mimeType,
    buffer: zstdCompressSync(header),
  });
  await expect(page.getByRole('alert')).toContainText('256 MiB');
  await expect(button(page, '打开 JFR')).toBeEnabled();
});

async function verifyExport(page: Page, action: Locator, original: Buffer, name: string) {
  const download = page.waitForEvent('download');
  await action.click();
  const file = await download;
  expect(file.suggestedFilename()).toBe(name);
  expect((await readFile(await file.path())).equals(original)).toBe(true);
}

if (raw) {
  const archive = raw.replace(/\.jfr$/i, '.ssojfr');
  const standard = raw + '.zst';
  test('archive, Zstandard and raw JFR are interchangeable in comparisons and exports', async ({
    page,
  }) => {
    const original = await readFile(raw);
    const chooser = page.waitForEvent('filechooser');
    await button(page, '打开 JFR').click();
    await (await chooser).setFiles(standard);
    await expect(button(page, '录制')).toContainText(basename(standard), { timeout: 30000 });
    await expect(page.locator('.tree-row').first()).toBeVisible();
    await button(page, '录制详情').click();
    await expect(page.getByRole('dialog')).toContainText('Zstandard');
    await verifyExport(page, button(page, '导出原始 JFR'), original, basename(raw));
    await button(page, '高级选项').click();
    await page.getByRole('menuitem', { name: '录制对比' }).click();
    // Drop both real files in the same operation, without serializing their contents to strings.
    const picker = await page.evaluateHandle(() =>
      Object.assign(document.createElement('input'), { type: 'file', multiple: true }),
    );
    await picker.setInputFiles([raw, archive]);
    const dataTransfer = await picker.evaluateHandle((el) => {
      const data = new DataTransfer();
      for (const file of el.files!) data.items.add(file);
      return data;
    });
    await page.locator('.app').dispatchEvent('drop', { dataTransfer });
    await expect(button(page, '录制')).toContainText(basename(archive), { timeout: 30000 });
    await expect(button(page, '基线 (Before)')).toContainText(basename(standard));
    await expect(button(page, '目标 (After)')).toContainText(basename(archive));
    const row = page.locator('tbody tr').first();
    await expect(row).toBeVisible();
    expect(await row.locator('td').nth(1).innerText()).toEqual(
      await row.locator('td').nth(2).innerText(),
    );
    await expect(row.locator('td').nth(3)).toHaveText('0.00 pp');
    await button(page, '录制').click();
    await verifyExport(
      page,
      page.getByRole('menuitem', { name: '导出原始 JFR' }),
      original,
      basename(raw),
    );
    await button(page, '录制').click();
    await page.getByRole('menuitem', { name: '关闭录制' }).click();
    await expect(button(page, '录制')).toHaveText(basename(raw));
    await button(page, '录制详情').click();
    await verifyExport(page, button(page, '导出原始 JFR'), original, basename(raw));
    await expect(page.getByRole('alert')).toHaveCount(0);
  });

  test('arbitrary Zstd frame boundaries preserve complete JFR chunks and reject partial output', async ({
    page,
  }) => {
    const original = await readFile(raw);
    const compressed = Buffer.concat([
      zstdCompressSync(original.subarray(0, 37)),
      zstdCompressSync(original.subarray(37)),
    ]);
    await input(page).setInputFiles({ name: 'split.jfr.zst', mimeType, buffer: compressed });
    await expect(button(page, '录制')).toContainText('split.jfr.zst', { timeout: 30000 });
    await button(page, '录制详情').click();
    await verifyExport(page, button(page, '导出原始 JFR'), original, 'split.jfr');
    const badChecksum = await readFile(standard);
    badChecksum[badChecksum.length - 1] ^= 1;
    const malformed = [
      badChecksum,
      compressed.subarray(0, -1),
      Buffer.concat([compressed, Buffer.from('trailing')]),
      zstdCompressSync(original.subarray(0, -1)),
    ];
    const blocks = await readFile(archive);
    const badBlock = Buffer.from(blocks);
    badBlock[28] ^= 1;
    for (const [name, inputs] of [
      ['invalid.jfr.zst', malformed],
      [
        'invalid.ssojfr',
        [badBlock, blocks.subarray(0, -1), Buffer.concat([blocks, Buffer.from('trailing')])],
      ],
    ] as const) {
      for (const buffer of inputs) {
        await input(page).setInputFiles({ name, mimeType, buffer });
        await expect(page.getByRole('alert')).toContainText('CORRUPT_INPUT', { timeout: 30000 });
        await expect(button(page, '录制')).toContainText('split.jfr.zst');
        await button(page, '关闭').click();
      }
    }
  });

  test('cancelling a file read stops the batch or export and keeps the active workspace', async ({
    page,
  }) => {
    await input(page).setInputFiles(standard);
    await expect(button(page, '录制')).toContainText(basename(standard), { timeout: 30000 });
    // Simulate a slow local disk so the cancel buttons can be tested even with a tiny input.
    await page.workers()[0].evaluate(() => {
      const read = Blob.prototype.arrayBuffer;
      Blob.prototype.arrayBuffer = async function () {
        await new Promise((resolve) => setTimeout(resolve, 300));
        return read.call(this);
      };
    });
    await input(page).setInputFiles([archive, raw]);
    await expect(page.locator('.loading progress')).toBeVisible();
    await button(page, '取消导入').click();
    await expect(page.locator('.loading')).toHaveCount(0);
    await expect(button(page, '录制')).toContainText(basename(standard));
    await button(page, '录制').click();
    await expect(page.getByRole('menuitem').filter({ hasText: basename(archive) })).toHaveCount(0);
    const downloads: string[] = [];
    page.on('download', (item) => downloads.push(item.suggestedFilename()));
    await page.getByRole('menuitem', { name: '导出原始 JFR' }).click();
    await button(page, '取消导出').click();
    await expect(page.locator('.loading')).toHaveCount(0);
    await expect(page.getByRole('alert')).toHaveCount(0);
    await button(page, '录制详情').click();
    await verifyExport(page, button(page, '导出原始 JFR'), await readFile(raw), basename(raw));
    expect(downloads).toEqual([basename(raw)]);
  });
}
