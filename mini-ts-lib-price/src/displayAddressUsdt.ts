export type AddressResponse = {
  address: string;
  address_amount: number;
  usdt: number;
  change_percent?: number;
};

export type AddressDisplay = {
  value: string;
  change?: string;
};

export function formatUsdtValue(usdt: number): string {
  return `${usdt.toLocaleString("en-US", {
    minimumFractionDigits: 2,
    maximumFractionDigits: 2,
  })} USDT`;
}

export function formatChangePercent(changePercent: number): string {
  return `${changePercent >= 0 ? "+" : ""}${changePercent.toFixed(2)}%`;
}

export async function displayAddressUsdt(
  apiBase: string,
  address: string,
  timestamp?: number,
): Promise<AddressDisplay> {
  const query =
    timestamp === undefined ? "" : `?timestamp=${encodeURIComponent(String(timestamp))}`;
  const response = await fetch(`${apiBase}/bitcoin/address/${address}${query}`);
  if (!response.ok) {
    throw new Error(`api ${response.status}`);
  }
  const body = (await response.json()) as AddressResponse;
  if (typeof body.usdt !== "number" || !Number.isFinite(body.usdt)) {
    throw new Error("missing usdt field");
  }
  const change =
    typeof body.change_percent === "number" && Number.isFinite(body.change_percent)
      ? formatChangePercent(body.change_percent)
      : undefined;
  return { value: formatUsdtValue(body.usdt), change };
}
