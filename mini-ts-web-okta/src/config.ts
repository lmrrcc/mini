function trimTrailingSlash(value: string): string {
  return value.replace(/\/$/, "");
}

function browserOrigin(): string {
  if (typeof window === "undefined") {
    return "";
  }
  return window.location.origin;
}

export function oktaApiBase(): string {
  const configured = import.meta.env.VITE_OKTA_API_URL;
  return configured && configured.length > 0 ? trimTrailingSlash(configured) : "";
}

export function miniApiBase(): string {
  const configured = import.meta.env.VITE_MINI_API_URL;
  return configured && configured.length > 0 ? trimTrailingSlash(configured) : "";
}

export function oktaClientId(): string {
  return import.meta.env.VITE_OKTA_CLIENT_ID ?? "";
}

export function oktaClientSecret(): string {
  return import.meta.env.VITE_OKTA_CLIENT_SECRET ?? "";
}

export function oktaAllowedEmail(): string {
  return import.meta.env.VITE_OKTA_ALLOWED_EMAIL ?? "";
}

export function appCallbackUrl(): string {
  return `${browserOrigin()}/app/callback`;
}
