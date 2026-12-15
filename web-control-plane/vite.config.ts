import tailwindcss from '@tailwindcss/vite';
import react from '@vitejs/plugin-react';
import {defineConfig} from 'vite';

export default defineConfig({
  plugins: [react(), tailwindcss()],
  server: {
    port: 3000,
    host: '0.0.0.0',
    hmr: process.env.DISABLE_HMR !== 'true',
    proxy: {
      '/api': {target: 'http://127.0.0.1:8080', changeOrigin: true},
      '/ws': {target: 'ws://127.0.0.1:8080', ws: true},
    },
  },
});
