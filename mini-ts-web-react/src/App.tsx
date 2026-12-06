import { useEffect, useState } from "react";

import { displayAddressUsdt } from "mini-ts-lib-price";

type Props = {
  apiBase: string;
  address: string;
  timestamp?: number;
};

export function App({ apiBase, address, timestamp }: Props) {
  const [value, setValue] = useState("…");
  const [change, setChange] = useState<string>();

  useEffect(() => {
    let active = true;
    displayAddressUsdt(apiBase, address, timestamp)
      .then((formatted) => {
        if (active) {
          setValue(formatted.value);
          setChange(formatted.change);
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

  return (
    <>
      <div data-testid="usdt-value">{value}</div>
      {change && <div data-testid="usdt-change">{change} since the day before</div>}
    </>
  );
}
