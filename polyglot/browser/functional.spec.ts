import { expect, test } from "@playwright/test";

for (const framework of ["react", "vue"]) {
  const url = process.env[`MINI_${framework.toUpperCase()}_URL`];
  if (!url) throw new Error(`Missing ${framework} URL`);
  test(`${framework} shows the value returned through the real API and prices service`, async ({ page }) => {
    const response = page.waitForResponse(response => response.url().includes("/bitcoin/address/"));
    await page.goto(url);
    expect((await response).status()).toBe(200);
    await expect(page.getByTestId("usdt-value")).toHaveText("68,119.89 USDT");
    await expect(page.getByTestId("usdt-fee")).toHaveText("Fee 340.60 USDT");
    await expect(page.getByTestId("usdt-net")).toHaveText("Net 67,779.29 USDT");
  });
  test(`${framework} shows an upstream failure`, async ({ page }) => {
    const response = page.waitForResponse(response => response.url().includes("/bitcoin/address/"));
    await page.goto(`${url}?timestamp=1700000001`);
    expect((await response).status()).toBe(502);
    await expect(page.getByTestId("usdt-value")).toHaveText("error");
    await expect(page.getByTestId("usdt-fee")).toHaveCount(0);
  });
}
