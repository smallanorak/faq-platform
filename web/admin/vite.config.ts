import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import { fileURLToPath, URL } from 'node:url'

export default defineConfig({
  // 部署基址：本地直连与独立站点用 /admin/；挂在 /faq/ 反代后面时构建传 ADMIN_BASE=/faq/admin/
  base: process.env.ADMIN_BASE || '/admin/',
  plugins: [vue()],
  resolve: {
    alias: { '@': fileURLToPath(new URL('./src', import.meta.url)) }
  },
  server: {
    port: 5174,
    proxy: {
      // 本地默认连本机后端；要看线上数据时传 ADMIN_API_PROXY=http://www.nohub.site
      '/api': { target: process.env.ADMIN_API_PROXY || 'http://localhost:8080', changeOrigin: true }
    }
  },
  build: {
    outDir: '../../faq-platform-server/src/main/resources/static/admin',
    emptyOutDir: true,
    chunkSizeWarningLimit: 1200,
    rollupOptions: {
      output: {
        // 依赖单独成块：改业务代码不会让浏览器重下 Element 与 echarts。
        // 用函数形式，只给已经在图里的模块分组，不强行把包入口拉进来
        manualChunks(id) {
          if (!id.includes('node_modules')) return
          if (id.includes('element-plus')) return 'vendor-element'
          if (id.includes('/echarts/') || id.includes('/zrender/')) return 'vendor-echarts'
          if (id.includes('/vue/') || id.includes('/@vue/') || id.includes('vue-router')) return 'vendor-vue'
          return
        }
      }
    }
  }
})