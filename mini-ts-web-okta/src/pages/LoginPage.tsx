import { FormEvent, useState } from "react";

import {
  appCallbackUrl,
  encodeQuery,
  oktaAllowedEmail,
  oktaApiBase,
  oktaClientId,
} from "../config";

export function LoginPage() {
  const defaultEmail = oktaAllowedEmail();
  const [email, setEmail] = useState(defaultEmail);
  const [error, setError] = useState<string | null>(null);

  function onSubmit(event: FormEvent) {
    event.preventDefault();
    if (email !== defaultEmail) {
      setError("Only the test user may sign in");
      return;
    }
    const authorize = `${oktaApiBase()}/oauth2/default/v1/authorize?client_id=${encodeQuery(
      oktaClientId()
    )}&redirect_uri=${encodeQuery(appCallbackUrl())}&response_type=code&state=mini&login_hint=${encodeQuery(
      email
    )}&auto_approve=1`;
    window.location.assign(authorize);
  }

  return (
    <main>
      <h1>Mini Okta</h1>
      {error ? <p>{error}</p> : null}
      <form onSubmit={onSubmit}>
        <label htmlFor="email">Email</label>
        <input
          id="email"
          name="email"
          type="email"
          value={email}
          onChange={(event) => setEmail(event.target.value)}
          required
        />
        <button type="submit">Sign in</button>
      </form>
    </main>
  );
}
