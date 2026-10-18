import { defineConfig } from "@playwright/test";

export default defineConfig({
  testDir: ".",
  testMatch: process.env.CHERRY_TEST_PHASE === "visual" ? "visual.spec.ts" : "functional.spec.ts",
  outputDir: process.env.MINI_BROWSER_OUTPUT,
  snapshotPathTemplate: `${process.env.MINI_SNAPSHOT_DIR}/{testFilePath}/{arg}{ext}`,
  updateSnapshots: process.env.CHERRY_TEST_UPDATE_SNAPSHOTS === "1" ? "all" : "none",
  forbidOnly: true,
  retries: 0,
  workers: 1,
  reporter: [["json", { outputFile: process.env.MINI_BROWSER_REPORT }]],
  use: {
    browserName: "chromium",
    viewport: { width: 800, height: 600 },
    locale: "en-US",
    timezoneId: "UTC",
    colorScheme: "light",
    reducedMotion: "reduce",
    trace: "retain-on-failure",
    screenshot: "only-on-failure",
  },
});
