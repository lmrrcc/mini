interface ImportMetaEnv {
  readonly VITE_OKTA_API_URL?: string;
  readonly VITE_MINI_API_URL?: string;
  readonly VITE_OKTA_CLIENT_ID?: string;
  readonly VITE_OKTA_CLIENT_SECRET?: string;
  readonly VITE_OKTA_ALLOWED_EMAIL?: string;
}

interface ImportMeta {
  readonly env: ImportMetaEnv;
}
