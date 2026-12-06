export type AddressResponse = {
  address: string;
  address_amount: number;
  usdt: number;
};

export function formatUsdtValue(usdt: number): string {
  return `${usdt.toLocaleString("en-US", {
    minimumFractionDigits: 2,
    maximumFractionDigits: 2,
  })} USDT`;
}

export async function displayAddressUsdt(
  apiBase: string,
  address: string,
  timestamp?: number,
): Promise<string> {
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
  return formatUsdtValue(body.usdt);
}
