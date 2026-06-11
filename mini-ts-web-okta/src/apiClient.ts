export class ApiError extends Error {
  readonly status: number;

  constructor(status: number, message: string) {
    super(message);
    this.name = "ApiError";
    this.status = status;
  }
}

function userMessageForStatus(status: number, fallback: string): string {
  switch (status) {
    case 401:
      return "Your session has expired. Please sign in again.";
    case 403:
      return "You do not have permission to perform this action.";
    case 404:
      return "The requested resource was not found.";
    case 409:
      return "That address is already registered to another account.";
    case 422:
      return "The submitted value is not valid.";
    case 503:
      return "The service is temporarily unavailable. Please try again later.";
    default:
      return fallback;
  }
}

async function request<T>(
  url: string,
  init: RequestInit,
  parse: (value: unknown) => T,
): Promise<T> {
  let response: Response;
  try {
    response = await fetch(url, init);
  } catch {
    throw new ApiError(0, "Could not reach the service. Check your connection.");
  }
  if (!response.ok) {
    throw new ApiError(
      response.status,
      userMessageForStatus(response.status, `Request failed (${response.status})`),
    );
  }
  const payload: unknown = await response.json();
  return parse(payload);
}

export interface RegisteredAddressList {
  addresses: string[];
}

function parseRegisteredAddressList(value: unknown): RegisteredAddressList {
  if (
    typeof value === "object" &&
    value !== null &&
    "addresses" in value &&
    Array.isArray((value as { addresses: unknown }).addresses) &&
    (value as { addresses: unknown[] }).addresses.every((entry) => typeof entry === "string")
  ) {
    return { addresses: (value as { addresses: string[] }).addresses };
  }
  throw new ApiError(0, "Address list response did not match the expected shape.");
}

export interface IssuedTokens {
  accessToken: string;
  tokenType: string;
  expiresInSeconds: number;
}

function parseIssuedTokens(value: unknown): IssuedTokens {
  if (
    typeof value === "object" &&
    value !== null &&
    typeof (value as { access_token: unknown }).access_token === "string" &&
    typeof (value as { token_type: unknown }).token_type === "string" &&
    typeof (value as { expires_in: unknown }).expires_in === "number"
  ) {
    const token = value as { access_token: string; token_type: string; expires_in: number };
    return {
      accessToken: token.access_token,
      tokenType: token.token_type,
      expiresInSeconds: token.expires_in,
    };
  }
  throw new ApiError(0, "Token response did not match the expected shape.");
}

export function createMiniApiClient(baseUrl: string, accessToken: string) {
  const authHeaders = { Authorization: `Bearer ${accessToken}` };
  return {
    async listAddresses(signal?: AbortSignal): Promise<RegisteredAddressList> {
      return request(
        `${baseUrl}/bitcoin/addresses`,
        { headers: authHeaders, signal },
        parseRegisteredAddressList,
      );
    },
    async registerAddress(address: string): Promise<void> {
      await request(
        `${baseUrl}/bitcoin/addresses`,
        {
          method: "POST",
          headers: { "Content-Type": "application/json", ...authHeaders },
          body: JSON.stringify({ address }),
        },
        () => undefined,
      );
    },
  };
}

export async function exchangeAuthorizationCode(
  oktaBaseUrl: string,
  params: {
    clientId: string;
    clientSecret: string;
    code: string;
    redirectUri: string;
  },
): Promise<IssuedTokens> {
  const body = new URLSearchParams({
    grant_type: "authorization_code",
    client_id: params.clientId,
    client_secret: params.clientSecret,
    code: params.code,
    redirect_uri: params.redirectUri,
  });
  return request(
    `${oktaBaseUrl}/oauth2/default/v1/token`,
    {
      method: "POST",
      headers: { "Content-Type": "application/x-www-form-urlencoded" },
      body: body.toString(),
    },
    parseIssuedTokens,
  );
}
