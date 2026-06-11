import { FormEvent, useEffect, useState } from "react";
import { useNavigate } from "react-router-dom";

import { ApiError, createMiniApiClient } from "../apiClient";
import { miniApiBase } from "../config";

const DEFAULT_ADDRESS = "bc1qxy2kgdygjrsqtzq2n0yrf2493p83kkfjhx0wlh";

type AddressListState =
  | { phase: "idle" }
  | { phase: "loading" }
  | { phase: "loaded"; addresses: string[] }
  | { phase: "error"; message: string };

type RegistrationState =
  | { phase: "idle" }
  | { phase: "submitting" }
  | { phase: "registered" }
  | { phase: "error"; message: string };

function readAccessToken(): string | null {
  const fromHash = new URLSearchParams(window.location.hash.slice(1)).get("access_token");
  if (fromHash) {
    return fromHash;
  }
  return sessionStorage.getItem("access_token");
}

export function AppPage() {
  const navigate = useNavigate();
  const [accessToken, setAccessToken] = useState<string | null>(null);
  const [address, setAddress] = useState(DEFAULT_ADDRESS);
  const [registration, setRegistration] = useState<RegistrationState>({ phase: "idle" });
  const [addressList, setAddressList] = useState<AddressListState>({ phase: "idle" });

  useEffect(() => {
    const token = readAccessToken();
    if (!token) {
      navigate("/login", { replace: true });
      return;
    }
    sessionStorage.setItem("access_token", token);
    setAccessToken(token);
  }, [navigate]);

  useEffect(() => {
    if (!accessToken) {
      return;
    }
    const controller = new AbortController();
    setAddressList({ phase: "loading" });
    const client = createMiniApiClient(miniApiBase(), accessToken);
    client
      .listAddresses(controller.signal)
      .then((data) => setAddressList({ phase: "loaded", addresses: data.addresses }))
      .catch((error: unknown) => {
        if (controller.signal.aborted) {
          return;
        }
        const message = error instanceof ApiError ? error.message : "Could not load addresses.";
        setAddressList({ phase: "error", message });
      });
    return () => controller.abort();
  }, [accessToken, registration]);

  async function onRegister(event: FormEvent) {
    event.preventDefault();
    if (!accessToken) {
      return;
    }
    setRegistration({ phase: "submitting" });
    try {
      await createMiniApiClient(miniApiBase(), accessToken).registerAddress(address);
      setRegistration({ phase: "registered" });
    } catch (error: unknown) {
      const message = error instanceof ApiError ? error.message : "Registration failed.";
      setRegistration({ phase: "error", message });
    }
  }

  if (!accessToken) {
    return (
      <main>
        <p data-testid="auth-state">Checking session…</p>
      </main>
    );
  }

  return (
    <main>
      <p data-testid="signed-in">Signed in</p>
      <form onSubmit={onRegister}>
        <label htmlFor="address">Bitcoin address</label>
        <input
          id="address"
          data-testid="address-input"
          value={address}
          onChange={(event) => setAddress(event.target.value)}
        />
        <button
          type="submit"
          data-testid="register-address"
          disabled={registration.phase === "submitting"}
        >
          {registration.phase === "submitting" ? "Registering…" : "Register address"}
        </button>
      </form>
      <div
        data-testid="register-status"
        data-status={registration.phase === "registered" ? "success" : undefined}
        role="status"
      >
        {registration.phase === "registered" ? (
          <span data-testid="register-success">Registered</span>
        ) : registration.phase === "error" ? (
          <span data-testid="register-error" role="alert">
            {registration.message}
          </span>
        ) : registration.phase === "submitting" ? (
          "Registering…"
        ) : null}
      </div>
      <ul
        data-testid="address-list"
        data-loaded={
          addressList.phase === "loaded"
            ? "true"
            : addressList.phase === "error"
              ? "error"
              : undefined
        }
      >
        {addressList.phase === "loading" && <li data-testid="address-list-loading">Loading…</li>}
        {addressList.phase === "error" && (
          <li data-testid="address-list-error" role="alert">
            {addressList.message}
          </li>
        )}
        {addressList.phase === "loaded" &&
          addressList.addresses.map((registeredAddress) => (
            <li key={registeredAddress} data-testid="registered-address">
              {registeredAddress}
            </li>
          ))}
      </ul>
    </main>
  );
}
