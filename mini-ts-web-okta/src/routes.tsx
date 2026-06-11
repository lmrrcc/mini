import { ReactElement } from "react";
import { Navigate, Route, Routes } from "react-router-dom";

import { AppPage } from "./pages/AppPage";
import { CallbackPage } from "./pages/CallbackPage";
import { LoginPage } from "./pages/LoginPage";

function hasAccessToken(): boolean {
  if (typeof window === "undefined") {
    return false;
  }
  if (new URLSearchParams(window.location.hash.slice(1)).get("access_token")) {
    return true;
  }
  return sessionStorage.getItem("access_token") !== null;
}

function RequireAuth({ children }: { children: ReactElement }): ReactElement {
  return hasAccessToken() ? children : <Navigate to="/login" replace />;
}

export function AppRoutes() {
  return (
    <Routes>
      <Route path="/login" element={<LoginPage />} />
      <Route path="/app/callback" element={<CallbackPage />} />
      <Route
        path="/app"
        element={
          <RequireAuth>
            <AppPage />
          </RequireAuth>
        }
      />
      <Route path="/" element={<Navigate to="/login" replace />} />
      <Route path="*" element={<Navigate to="/login" replace />} />
    </Routes>
  );
}
