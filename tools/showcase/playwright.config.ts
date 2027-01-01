import { defineConfig } from '@playwright/test';

const base = process.env.SHOWCASE_BASE ?? '/SSOptimizer/showcase/';
const baseURL = new URL(base, 'http://127.0.0.1:5197').href;

export default defineConfig({
  testDir: './tests',
  use: { baseURL, locale: 'zh-CN', viewport: { width: 1366, height: 864 }, reducedMotion: 'reduce' },
  projects: [
    {
      name: 'chromium',
      use: { browserName: 'chromium', launchOptions: { executablePath: process.env.CHROMIUM_PATH } },
    },
    { name: 'firefox', use: { browserName: 'firefox' } },
    {
      name: 'webkit',
      use: { browserName: 'webkit', launchOptions: { executablePath: process.env.WEBKIT_PATH } },
    },
  ],
  webServer: {
    command: 'pnpm exec astro preview --ignore-lock --host 127.0.0.1 --port 5197',
    url: baseURL,
  },
});
