import { resolve } from 'node:path'
import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

function portalFallback(server) {
  server.middlewares.use((request, response, next) => {
    const path = request.url?.split('?')[0] ?? ''
    if (path === '/') {
      response.writeHead(302, { Location: '/app' })
      response.end()
      return
    }
    const portal = path.match(/^\/(app|admin)(?:\/|$)/)?.[1]
    if (portal && request.headers.accept?.includes('text/html') && !path.includes('.')) {
      request.url = '/' + portal + '/index.html'
    }
    next()
  })
}

export default defineConfig({
  plugins: [
    vue(),
    { name: 'portal-fallback', configureServer: portalFallback, configurePreviewServer: portalFallback }
  ],
  server: {
    proxy: { '/api': { target: process.env.VITE_API_TARGET || 'http://localhost:8080' } }
  },
  preview: {
    proxy: { '/api': { target: process.env.VITE_API_TARGET || 'http://localhost:8080' } }
  },
  build: {
    rollupOptions: {
      input: {
        app: resolve(import.meta.dirname, 'app/index.html'),
        admin: resolve(import.meta.dirname, 'admin/index.html')
      }
    }
  }
})
