import { resolve } from 'node:path'
import react from '@vitejs/plugin-react'
import { defineConfig } from 'electron-vite'

const alias = { '@shared': resolve(__dirname, 'src/shared') }

export default defineConfig({
  main: { resolve: { alias } },
  preload: {
    resolve: { alias },
    build: {
      rollupOptions: {
        input: {
          studio: resolve(__dirname, 'src/preload/studio.ts'),
          singBrowser: resolve(__dirname, 'src/preload/singBrowser.ts'),
        },
      },
    },
  },
  renderer: { resolve: { alias }, plugins: [react()], worker: { format: 'es' } },
})
