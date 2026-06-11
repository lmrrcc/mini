import { FormEvent, useState } from "react";

import { appCallbackUrl, oktaAllowedEmail, oktaApiBase, oktaClientId } from "../config";

const EMAIL_PATTERN = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;

function buildAuthorizeUrl(email: string): string {
  const params = new URLSearchParams({
    client_id: oktaClientId(),
    redirect_uri: appCallbackUrl(),
    response_type: "code",
    state: "mini",
    login_hint: email,
    auto_approve: "1",
  });
  return `${oktaApiBase()}/oauth2/default/v1/authorize?${params.toString()}`;
}

export function LoginPage() {
  const allowedEmail = oktaAllowedEmail();
  const [email, setEmail] = useState(allowedEmail);
  const [error, setError] = useState<string | null>(null);

  function onSubmit(event: FormEvent) {
    event.preventDefault();
    if (!EMAIL_PATTERN.test(email)) {
      setError("Enter a valid email address.");
      return;
    }
    if (email !== allowedEmail) {
      setError("Only the configured test user may sign in.");
      return;
    }
    window.location.assign(buildAuthorizeUrl(email));
  }

  return (
    <main>
      <h1>Mini Okta</h1>
      {error ? (
        <p id="login-error" role="alert">
          {error}
        </p>
      ) : null}
      <form onSubmit={onSubmit}>
        <label htmlFor="email">Email</label>
        <input
          id="email"
          name="email"
          type="email"
          value={email}
          aria-invalid={error ? true : undefined}
          aria-describedby={error ? "login-error" : undefined}
          onChange={(event) => setEmail(event.target.value)}
          required
        />
        <button type="submit">Sign in</button>
      </form>
    </main>
  );
}
