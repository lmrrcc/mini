import react from "@vitejs/plugin-react";
import type { Plugin } from "vite";
import { defineConfig } from "vite";

function healthEndpoint(): Plugin {
  return {
    name: "health-endpoint",
    configureServer(server) {
      server.middlewares.use("/health", (_request, response) => {
        response.statusCode = 200;
        response.setHeader("Content-Type", "text/plain");
        response.end("ok");
      });
    },
    configurePreviewServer(server) {
      server.middlewares.use("/health", (_request, response) => {
        response.statusCode = 200;
        response.setHeader("Content-Type", "text/plain");
        response.end("ok");
      });
    },
  };
}

export default defineConfig({
  plugins: [react(), healthEndpoint()],
  server: {
    host: true,
    port: 3101,
    proxy: {
      "/oauth2": {
        target: "http://127.0.0.1:3100",
        changeOrigin: true,
      },
      "/bitcoin": {
        target: "http://127.0.0.1:3000",
        changeOrigin: true,
      },
    },
  },
  preview: {
    host: true,
    port: 3101,
    proxy: {
      "/oauth2": {
        target: "http://127.0.0.1:3100",
        changeOrigin: true,
      },
      "/bitcoin": {
        target: "http://127.0.0.1:3000",
        changeOrigin: true,
      },
    },
  },
});
