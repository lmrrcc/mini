import { createApp } from "vue";
import App from "./App.vue";
import "./style.css";
const timestamp = Number(new URLSearchParams(window.location.search).get("timestamp") ?? "1700000000");
const address = "bc1qxy2kgdygjrsqtzq2n0yrf2493p83kkfjhx0wlh";
const accessToken = new URLSearchParams(window.location.hash.slice(1)).get("access_token") ?? undefined;
const element = document.getElementById("app");
if (!element) throw new Error("Application root is missing");
createApp(App, { apiBase: "", address, timestamp, accessToken }).mount(element);
