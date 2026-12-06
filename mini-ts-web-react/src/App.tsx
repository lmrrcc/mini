import { useEffect, useState } from "react";

import { displayAddressUsdt } from "mini-ts-lib-price";

type Props = {
  apiBase: string;
  address: string;
  timestamp?: number;
};

export function App({ apiBase, address, timestamp }: Props) {
  const [value, setValue] = useState("…");

  useEffect(() => {
    let active = true;
    displayAddressUsdt(apiBase, address, timestamp)
      .then((formatted) => {
        if (active) {
          setValue(formatted);
        }
      })
      .catch(() => {
        if (active) {
          setValue("error");
        }
      });
    return () => {
      active = false;
    };
  }, [apiBase, address, timestamp]);

  return <div data-testid="usdt-value">{value}</div>;
}
