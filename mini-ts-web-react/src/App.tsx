import { useEffect, useState } from "react";

import { displayAddressUsdt, displayPortfolioTotal } from "mini-ts-lib-price";

type Props = {
  apiBase: string;
  address: string;
  timestamp?: number;
  accessToken?: string;
};

export function App({ apiBase, address, timestamp, accessToken }: Props) {
  const [value, setValue] = useState("…");
  const [total, setTotal] = useState("…");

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

  useEffect(() => {
    if (!accessToken) {
      return;
    }
    let active = true;
    displayPortfolioTotal(apiBase, accessToken, timestamp)
      .then((formatted) => {
        if (active) {
          setTotal(formatted);
        }
      })
      .catch(() => {
        if (active) {
          setTotal("error");
        }
      });
    return () => {
      active = false;
    };
  }, [apiBase, accessToken, timestamp]);

  return (
    <>
      <div data-testid="usdt-value">{value}</div>
      {accessToken && <div data-testid="portfolio-total">Total {total}</div>}
    </>
  );
}
