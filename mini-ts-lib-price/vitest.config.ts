import { defineConfig } from "vitest/config";

const jsonReportOutputFile = process.env.VITEST_JSON_REPORT;
const coverageReportsDirectory = process.env.VITEST_COVERAGE_DIR;

export default defineConfig({
  test: {
    environment: "node",
    reporters: jsonReportOutputFile ? ["default", "json"] : ["default"],
    outputFile: jsonReportOutputFile ? { json: jsonReportOutputFile } : undefined,
    coverage: {
      provider: "v8",
      enabled: Boolean(coverageReportsDirectory),
      reportsDirectory: coverageReportsDirectory ?? "coverage",
      reporter: ["lcov", "text"],
    },
  },
});
