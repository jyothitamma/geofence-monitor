import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';

// Everything is bundled into dist/: no CDN, no web fonts, no map tiles (the site is air-gapped).
export default defineConfig({
  plugins: [react()],
  build: { sourcemap: false, chunkSizeWarningLimit: 1500 },
  server: { proxy: { '/api': 'http://localhost:8080', '/health': 'http://localhost:8080' } },
  test: { environment: 'node' },
});
