import { FormEvent, useEffect, useState } from "react";
import { useNavigate } from "react-router-dom";

import { miniApiBase } from "../config";

const defaultAddress = "bc1qxy2kgdygjrsqtzq2n0yrf2493p83kkfjhx0wlh";

function readAccessToken(): string | null {
  const hash = new URLSearchParams(window.location.hash.slice(1));
  const fromHash = hash.get("access_token");
  if (fromHash) {
    return fromHash;
  }
  return sessionStorage.getItem("access_token");
}

export function AppPage() {
  const navigate = useNavigate();
  const [token, setToken] = useState<string | null>(null);
  const [address, setAddress] = useState(defaultAddress);
  const [status, setStatus] = useState("");
  const [addresses, setAddresses] = useState<string[]>([]);
  const [listState, setListState] = useState<"idle" | "loaded" | "error">("idle");

  useEffect(() => {
    const accessToken = readAccessToken();
    if (!accessToken) {
      navigate("/login", { replace: true });
      return;
    }
    sessionStorage.setItem("access_token", accessToken);
    setToken(accessToken);
  }, [navigate]);

  useEffect(() => {
    if (!token) {
      return;
    }
    let active = true;
    setListState("idle");
    fetch(`${miniApiBase()}/bitcoin/addresses`, {
      headers: { Authorization: `Bearer ${token}` },
    })
      .then(async (response) => {
        if (!response.ok) {
          throw new Error("list failed");
        }
        return (await response.json()) as { addresses: string[] };
      })
      .then((data) => {
        if (!active) {
          return;
        }
        setAddresses(data.addresses ?? []);
        setListState("loaded");
      })
      .catch(() => {
        if (active) {
          setListState("error");
        }
      });
    return () => {
      active = false;
    };
  }, [token, status]);

  async function onRegister(event: FormEvent) {
    event.preventDefault();
    if (!token) {
      return;
    }
    setStatus("Registering…");
    const response = await fetch(`${miniApiBase()}/bitcoin/addresses`, {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        Authorization: `Bearer ${token}`,
      },
      body: JSON.stringify({ address }),
    });
    if (response.status === 201) {
      setStatus("Registered");
      return;
    }
    setStatus(`Failed: ${response.status}`);
  }

  if (!token) {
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
        <button type="submit" data-testid="register-address">
          Register address
        </button>
      </form>
      <div
        data-testid="register-status"
        data-status={status === "Registered" ? "success" : undefined}
      >
        {status === "Registered" ? (
          <span data-testid="register-success">Registered</span>
        ) : (
          status
        )}
      </div>
      <ul
        data-testid="address-list"
        data-loaded={listState === "loaded" ? "true" : listState === "error" ? "error" : undefined}
      >
        {addresses.map((item) => (
          <li key={item} data-testid="registered-address">
            {item}
          </li>
        ))}
      </ul>
    </main>
  );
}
