import { useEffect, useState } from "react";
import { Link, useNavigate, useSearchParams } from "react-router-dom";

import { ApiError, exchangeAuthorizationCode } from "../apiClient";
import { appCallbackUrl, oktaApiBase, oktaClientId, oktaClientSecret } from "../config";

export function CallbackPage() {
  const [search] = useSearchParams();
  const navigate = useNavigate();
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    if (search.get("error")) {
      setError("Sign-in was denied.");
      return;
    }
    const code = search.get("code");
    if (!code) {
      setError("The sign-in response was missing an authorization code.");
      return;
    }
    const controller = new AbortController();
    exchangeAuthorizationCode(oktaApiBase(), {
      clientId: oktaClientId(),
      clientSecret: oktaClientSecret(),
      code,
      redirectUri: appCallbackUrl(),
    })
      .then((tokens) => {
        if (controller.signal.aborted) {
          return;
        }
        const hash = new URLSearchParams({
          access_token: tokens.accessToken,
          token_type: tokens.tokenType,
          expires_in: String(tokens.expiresInSeconds),
        });
        navigate(`/app#${hash.toString()}`, { replace: true });
      })
      .catch((cause: unknown) => {
        if (controller.signal.aborted) {
          return;
        }
        setError(cause instanceof ApiError ? cause.message : "Sign-in could not be completed.");
      });
    return () => controller.abort();
  }, [navigate, search]);

  if (error) {
    return (
      <main>
        <p role="alert">{error}</p>
        <Link to="/login">Back</Link>
      </main>
    );
  }

  return (
    <main>
      <p data-testid="callback-loading">Completing sign-in…</p>
    </main>
  );
}
