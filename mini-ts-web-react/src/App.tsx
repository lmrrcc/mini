import { useEffect, useState } from "react";

import { type AddressDisplay, displayAddressUsdt } from "mini-ts-lib-price";

type Props = {
  apiBase: string;
  address: string;
  timestamp?: number;
};

export function App({ apiBase, address, timestamp }: Props) {
  const [value, setValue] = useState("…");
  const [display, setDisplay] = useState<AddressDisplay>();

  useEffect(() => {
    let active = true;
    displayAddressUsdt(apiBase, address, timestamp)
      .then((formatted) => {
        if (active) {
          setValue(formatted.value);
          setDisplay(formatted);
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
      {display && <div data-testid="usdt-fee">Fee {display.fee}</div>}
      {display && <div data-testid="usdt-net">Net {display.net}</div>}
    </>
  );
}
