import { defineConfig } from 'vite';

export default defineConfig({
  build: {
    outDir: '../server/webdist',
    emptyOutDir: true,
    target: 'es2022',
  },
  server: {
    port: 5173,
    proxy: {
      '/v1': 'http://127.0.0.1:8089',
      '/health': 'http://127.0.0.1:8089',
    },
  },
});
