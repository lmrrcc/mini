export interface AddressValue {
  address: string;
  addressAmountSats: number;
  usdt: number;
}

export class AddressValueError extends Error {
  readonly status: number;

  constructor(status: number, message: string) {
    super(message);
    this.name = "AddressValueError";
    this.status = status;
  }
}

function buildAddressValueUrl(apiBase: string, address: string, timestamp?: number): string {
  const query =
    timestamp === undefined ? "" : `?timestamp=${encodeURIComponent(String(timestamp))}`;
  return `${apiBase}/bitcoin/address/${address}${query}`;
}

function parseAddressValue(payload: unknown): AddressValue {
  if (
    typeof payload === "object" &&
    payload !== null &&
    typeof (payload as { address: unknown }).address === "string" &&
    typeof (payload as { address_amount: unknown }).address_amount === "number" &&
    typeof (payload as { usdt: unknown }).usdt === "number" &&
    Number.isFinite((payload as { usdt: number }).usdt)
  ) {
    const value = payload as { address: string; address_amount: number; usdt: number };
    return {
      address: value.address,
      addressAmountSats: value.address_amount,
      usdt: value.usdt,
    };
  }
  throw new AddressValueError(0, "Address value response did not match the expected shape.");
}

export async function fetchAddressValue(
  apiBase: string,
  address: string,
  timestamp?: number,
): Promise<AddressValue> {
  const response = await fetch(buildAddressValueUrl(apiBase, address, timestamp));
  if (!response.ok) {
    throw new AddressValueError(response.status, `Address value request failed (${response.status}).`);
  }
  return parseAddressValue(await response.json());
}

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
  const value = await fetchAddressValue(apiBase, address, timestamp);
  return formatUsdtValue(value.usdt);
}
