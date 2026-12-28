import { defineConfig } from "vite"
import preact from "@preact/preset-vite"

export default defineConfig({
  plugins: [preact()],
  base: "./",
  define: { __APP_VERSION__: JSON.stringify(process.env.APP_VERSION ?? "dev") },
  build: { outDir: "dist", target: "es2020", chunkSizeWarningLimit: 2000 },
})
