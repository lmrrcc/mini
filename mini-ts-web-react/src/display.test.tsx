import { render, screen, waitFor } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";

import { App } from "./App";

describe("App", () => {
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("renders formatted USDT from API response", async () => {
    vi.stubGlobal(
      "fetch",
      vi.fn(async () => ({
        ok: true,
        json: async () => ({
          address: "bc1qtest",
          address_amount: 150000,
          usdt: 98432.1,
          change_percent: 2.3161,
        }),
      })),
    );

    render(
      <App apiBase="http://localhost:3000" address="bc1qtest" timestamp={1710000000} />,
    );

    await waitFor(() => {
      expect(screen.getByTestId("usdt-value")).toHaveTextContent("98,432.10 USDT");
      expect(screen.getByTestId("usdt-change")).toHaveTextContent("+2.32% since the day before");
    });
  });
});
