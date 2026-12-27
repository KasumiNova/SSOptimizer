import { mappings } from './src/mappings';
import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';
import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';

export default defineConfig({
  server: { fs: { allow: ['.', '../../bench/chart'] } },
  base: process.env.VITE_BASE_PATH || './',
  plugins: [
    react(),
    {
      name: 'profiler-offline',
      apply: 'build',
      enforce: 'post',
      generateBundle(_, bundle) {
        // Freeze this build's shell together so the first offline reload also has Worker + WASM.
        const files = Object.keys(bundle).filter(
          (name) => name.startsWith('assets/') || name === 'index.html',
        );
        const entries = ['manifest.webmanifest', ...mappings.map(([, file]) => 'mappings/' + file)];
        const hash = createHash('sha256').update(JSON.stringify([...files, ...entries]));
        const index = bundle['index.html'];
        if (index?.type === 'asset') hash.update(index.source);
        for (const entry of entries) hash.update(readFileSync('public/' + entry));
        const sw = readFileSync('sw.js', 'utf8');
        const version = hash.update(sw).digest('hex').slice(0, 16);
        this.emitFile({
          type: 'asset',
          fileName: 'sw.js',
          source:
            'const VERSION=' +
            JSON.stringify(version) +
            ', FILES=' +
            JSON.stringify([...files, ...entries]) +
            ';\n' +
            sw,
        });
      },
    },
  ],
  worker: { format: 'es' },
  build: { target: 'es2022', outDir: 'dist', assetsInlineLimit: 0 },
});
