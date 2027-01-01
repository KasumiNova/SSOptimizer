import { defineConfig } from 'astro/config';

export default defineConfig({
  site: 'https://kasuminova.github.io',
  base: process.env.SHOWCASE_BASE || '/SSOptimizer/showcase/',
  trailingSlash: 'always',
  devToolbar: { enabled: false },
  vite: {
    // 将 Astro 的构建期依赖一起打入预渲染入口，避免从上层项目解析同名依赖。
    resolve: { noExternal: ['cookie'] },
    server: { fs: { allow: ['.', '../bench/chart', '../../docs/assets', '../../CHANGELOG.md'] } },
  },
});
