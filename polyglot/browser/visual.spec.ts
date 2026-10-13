import { expect, test } from "@playwright/test";

for (const framework of ["react", "vue"]) {
  const url = process.env[`MINI_${framework.toUpperCase()}_URL`];
  if (!url) throw new Error(`Missing ${framework} URL`);
  for (const state of ["value", "error"]) {
    test(`${framework} ${state} screenshot`, async ({ page }, testInfo) => {
      await page.goto(state === "value" ? url : `${url}?timestamp=1700000001`);
      await expect(page.getByTestId("usdt-value")).toHaveText(state === "value" ? "68,119.89 USDT" : "error");
      const screenshot = testInfo.outputPath("actual.png");
      await page.screenshot({ path: screenshot, animations: "disabled" });
      await testInfo.attach("actual screenshot", { path: screenshot, contentType: "image/png" });
      await expect(page).toHaveScreenshot(`${framework}-${state}.png`, { animations: "disabled", maxDiffPixels: 0 });
    });
  }
}
