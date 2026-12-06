function trimUrl(value: string): string {
  return value.replace(/\/$/, "");
}

export function oktaApiBase(): string {
  const configured = import.meta.env.VITE_OKTA_API_URL;
  if (configured && configured.length > 0) {
    return trimUrl(configured);
  }
  return "";
}

export function miniApiBase(): string {
  const configured = import.meta.env.VITE_MINI_API_URL;
  if (configured && configured.length > 0) {
    return trimUrl(configured);
  }
  return "";
}

export function oktaClientId(): string {
  return import.meta.env.VITE_OKTA_CLIENT_ID ?? "mini-test-client";
}

export function oktaClientSecret(): string {
  return import.meta.env.VITE_OKTA_CLIENT_SECRET ?? "mini-test-secret";
}

export function oktaAllowedEmail(): string {
  return import.meta.env.VITE_OKTA_ALLOWED_EMAIL ?? "luca@email.com";
}

export function appCallbackUrl(): string {
  return `${window.location.origin}/app/callback`;
}

export function encodeQuery(value: string): string {
  return encodeURIComponent(value);
}
