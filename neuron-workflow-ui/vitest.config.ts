import { fileURLToPath } from "node:url";
import react from "@vitejs/plugin-react";
import { defineConfig } from "vitest/config";

const sourceDirectory = fileURLToPath(new URL("./src", import.meta.url));
const styleMock = fileURLToPath(new URL("./src/test/mocks/styleMock.ts", import.meta.url));
const assetMock = fileURLToPath(new URL("./src/test/mocks/assetMock.ts", import.meta.url));

export default defineConfig({
  plugins: [react()],
  resolve: {
    alias: [
      { find: "@", replacement: sourceDirectory },
      { find: /\.(css|less|sass|scss)$/, replacement: styleMock },
      { find: /\.(svg|png|jpe?g|gif|webp|avif)$/, replacement: assetMock },
    ],
  },
  test: {
    clearMocks: true,
    css: true,
    environment: "jsdom",
    environmentOptions: {
      jsdom: {
        url: "http://localhost/",
      },
    },
    restoreMocks: true,
    setupFiles: ["./src/test/setup.ts"],
    // Keep jsdom workers bounded so a clean local/CI run is deterministic on
    // Windows; this does not exclude or shard any test files.
    pool: "threads",
    maxWorkers: 1,
    testTimeout: 5000,
    unstubGlobals: true,
  },
});
