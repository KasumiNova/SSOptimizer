import { defineConfig } from '@playwright/test';

const baseURL = 'http://127.0.0.1:5196/SSOptimizer/profile/';
export default defineConfig({
  testDir: 'tests',
  use: {
    baseURL,
    locale: 'zh-CN',
    launchOptions: { executablePath: process.env.CHROMIUM_PATH },
  },
  webServer: {
    command:
      'pnpm exec vite preview --base /SSOptimizer/profile/ --host 127.0.0.1 --port 5196 --strictPort',
    url: baseURL,
  },
});
