import { useEffect, useState } from "react";
import { Link, useNavigate, useSearchParams } from "react-router-dom";

import { appCallbackUrl, oktaApiBase, oktaClientId, oktaClientSecret } from "../config";

type TokenResponse = {
  access_token: string;
  token_type: string;
  expires_in: number;
};

export function CallbackPage() {
  const [search] = useSearchParams();
  const navigate = useNavigate();
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    const oauthError = search.get("error");
    if (oauthError) {
      setError("Sign-in was denied");
      return;
    }
    const code = search.get("code");
    if (!code) {
      setError("Missing authorization code");
      return;
    }
    let active = true;
    const tokenUrl = `${oktaApiBase()}/oauth2/default/v1/token`;
    const body = new URLSearchParams({
      grant_type: "authorization_code",
      client_id: oktaClientId(),
      client_secret: oktaClientSecret(),
      code,
      redirect_uri: appCallbackUrl(),
    });
    fetch(tokenUrl, {
      method: "POST",
      headers: { "Content-Type": "application/x-www-form-urlencoded" },
      body: body.toString(),
    })
      .then(async (response) => {
        if (!response.ok) {
          throw new Error("token exchange failed");
        }
        return (await response.json()) as TokenResponse;
      })
      .then((token) => {
        if (!active) {
          return;
        }
        const hash = new URLSearchParams({
          access_token: token.access_token,
          token_type: token.token_type,
          expires_in: String(token.expires_in),
        });
        navigate(`/app#${hash.toString()}`, { replace: true });
      })
      .catch(() => {
        if (active) {
          setError("Token exchange failed");
        }
      });
    return () => {
      active = false;
    };
  }, [navigate, search]);

  if (error) {
    return (
      <main>
        <p>{error}</p>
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
