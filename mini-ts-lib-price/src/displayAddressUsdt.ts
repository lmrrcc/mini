export type AddressResponse = {
  address: string;
  address_amount: number;
  usdt: number;
};

export type PortfolioTotalResponse = {
  address_count: number;
  address_amount: number;
  usdt: number;
};

export function formatUsdtValue(usdt: number): string {
  return `${usdt.toLocaleString("en-US", {
    minimumFractionDigits: 2,
    maximumFractionDigits: 2,
  })} USDT`;
}

function timestampQuery(timestamp?: number): string {
  return timestamp === undefined ? "" : `?timestamp=${encodeURIComponent(String(timestamp))}`;
}

async function formattedUsdt(response: Response): Promise<string> {
  if (!response.ok) {
    throw new Error(`api ${response.status}`);
  }
  const body = (await response.json()) as { usdt: number };
  if (typeof body.usdt !== "number" || !Number.isFinite(body.usdt)) {
    throw new Error("missing usdt field");
  }
  return formatUsdtValue(body.usdt);
}

export async function displayAddressUsdt(
  apiBase: string,
  address: string,
  timestamp?: number,
): Promise<string> {
  return formattedUsdt(
    await fetch(`${apiBase}/bitcoin/address/${address}${timestampQuery(timestamp)}`),
  );
}

export async function displayPortfolioTotal(
  apiBase: string,
  accessToken: string,
  timestamp?: number,
): Promise<string> {
  return formattedUsdt(
    await fetch(`${apiBase}/bitcoin/addresses/total${timestampQuery(timestamp)}`, {
      headers: { Authorization: `Bearer ${accessToken}` },
    }),
  );
}
