export type AddressResponse = {
  address: string;
  address_amount: number;
  usdt: number;
  fee_usdt: number;
  net_usdt: number;
};

export type AddressDisplay = {
  value: string;
  fee: string;
  net: string;
};

export function formatUsdtValue(usdt: number): string {
  return `${usdt.toLocaleString("en-US", {
    minimumFractionDigits: 2,
    maximumFractionDigits: 2,
  })} USDT`;
}

function formatField(body: AddressResponse, field: "usdt" | "fee_usdt" | "net_usdt"): string {
  const amount = body[field];
  if (typeof amount !== "number" || !Number.isFinite(amount)) {
    throw new Error(`missing ${field} field`);
  }
  return formatUsdtValue(amount);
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
  return {
    value: formatField(body, "usdt"),
    fee: formatField(body, "fee_usdt"),
    net: formatField(body, "net_usdt"),
  };
}
