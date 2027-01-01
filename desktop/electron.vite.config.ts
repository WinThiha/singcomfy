import { copyFileSync, createReadStream, existsSync, mkdirSync } from 'node:fs'
import { resolve } from 'node:path'
import react from '@vitejs/plugin-react'
import { defineConfig } from 'electron-vite'

const alias = { '@shared': resolve(__dirname, 'src/shared') }

const ORT_DIST_DIR = resolve(__dirname, 'node_modules/onnxruntime-web/dist')
const ORT_FILES: Array<{ name: string; mime: string }> = [
  { name: 'ort-wasm-simd-threaded.jsep.mjs', mime: 'text/javascript; charset=utf-8' },
  { name: 'ort-wasm-simd-threaded.jsep.wasm', mime: 'application/wasm' },
]

function ortAssetsPlugin() {
  const mimeMap = new Map(ORT_FILES.map((f) => [f.name, f.mime]))
  return {
    name: 'singcomfy-ort-assets',
    configureServer(server: {
      middlewares: {
        use: (path: string, handler: (req: { url?: string }, res: NodeJS.WritableStream & { setHeader: (k: string, v: string) => void; statusCode: number }, next: () => void) => void) => void
      }
    }) {
      server.middlewares.use('/ort', (req, res, next) => {
        const name = (req.url ?? '').split('?')[0].replace(/^\/+/, '')
        const mime = mimeMap.get(name)
        if (!mime) return next()
        const fullPath = resolve(ORT_DIST_DIR, name)
        if (!existsSync(fullPath)) return next()
        res.statusCode = 200
        res.setHeader('Content-Type', mime)
        res.setHeader('Cache-Control', 'no-cache')
        createReadStream(fullPath).pipe(res)
      })
    },
    writeBundle(options: { dir?: string }) {
      const outDir = resolve(options.dir ?? resolve(__dirname, 'out/renderer'), 'ort')
      mkdirSync(outDir, { recursive: true })
      for (const file of ORT_FILES) {
        const src = resolve(ORT_DIST_DIR, file.name)
        if (existsSync(src)) copyFileSync(src, resolve(outDir, file.name))
      }
    },
  }
}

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
  renderer: {
    resolve: { alias },
    plugins: [react(), ortAssetsPlugin()],
    optimizeDeps: { exclude: ['onnxruntime-web'] },
    worker: { format: 'es' },
  },
})
