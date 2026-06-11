import { useEffect, useState } from "react";

import { displayAddressUsdt } from "mini-ts-lib-price";

type Props = {
  apiBase: string;
  address: string;
  timestamp?: number;
};

type ValueState =
  | { phase: "loading" }
  | { phase: "loaded"; formatted: string }
  | { phase: "error"; message: string };

export function App({ apiBase, address, timestamp }: Props) {
  const [state, setState] = useState<ValueState>({ phase: "loading" });

  useEffect(() => {
    let active = true;
    setState({ phase: "loading" });
    displayAddressUsdt(apiBase, address, timestamp)
      .then((formatted) => {
        if (active) {
          setState({ phase: "loaded", formatted });
        }
      })
      .catch((error: unknown) => {
        if (active) {
          const message = error instanceof Error ? error.message : "Could not load value.";
          setState({ phase: "error", message });
        }
      });
    return () => {
      active = false;
    };
  }, [apiBase, address, timestamp]);

  if (state.phase === "error") {
    return (
      <div data-testid="usdt-value" role="alert">
        {state.message}
      </div>
    );
  }
  return (
    <div data-testid="usdt-value">{state.phase === "loaded" ? state.formatted : "…"}</div>
  );
}
