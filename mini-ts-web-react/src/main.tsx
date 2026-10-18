import React from "react";
import { createRoot } from "react-dom/client";
import { App } from "./App";
import "./style.css";
const timestamp = Number(new URLSearchParams(window.location.search).get("timestamp") ?? "1700000000");
const address = "bc1qxy2kgdygjrsqtzq2n0yrf2493p83kkfjhx0wlh";
const element = document.getElementById("app");
if (!element) throw new Error("Application root is missing");
createRoot(element).render(<App apiBase="" address={address} timestamp={timestamp} />);
