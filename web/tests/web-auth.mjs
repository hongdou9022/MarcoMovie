import assert from "node:assert/strict";

// Strings are bootstrap/device tokens. Web sessions must stay in cookies.
export function authHeaders(auth) {
  return typeof auth === "string" ? { Authorization: "Bearer " + auth } : auth;
}

export async function webLogin(worker, { username, password }, origin) {
  const url = new URL("/api/v2/auth/login", origin ?? await worker.ready);
  const response = await worker.dispatchFetch(url, {
    method: "POST",
    headers: { Origin: url.origin, "Content-Type": "application/json" },
    body: JSON.stringify({ username, password }),
  });
  const body = await response.json();
  assert.equal(response.status, 200, "fixture browser login");
  assert.ok(body.csrf && !body.accessToken && !body.refreshToken);
  const cookies = response.headers.getSetCookie().map(c => c.split(";")[0]);
  for (const name of ["__Host-ct-session", "__Host-ct-refresh"])
    assert.ok(cookies.some(c => c.startsWith(name + "=")), "missing browser cookie " + name);
  return { Origin: url.origin, Cookie: cookies.join("; "), "X-CSRF-Token": body.csrf };
}
