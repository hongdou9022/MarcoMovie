/** Accept HTTP(S) domain names and IP literals for feed requests, including every redirect. */
export function isFeedUrl(raw) {
  if (typeof raw !== "string") return false;
  let u;
  try {
    u = new URL(raw);
  } catch {
    return false;
  }
  const host = u.hostname.toLowerCase();
  return (
    (u.protocol === "https:" || u.protocol === "http:") &&
    u.port !== "0" &&
    !u.username &&
    !u.password &&
    !u.hash &&
    // URL already validated IPv4, bracketed IPv6 and the numeric port range.
    (host.startsWith("[") || (
      host.length <= 253 &&
      host.includes(".") &&
      host.split(".").every((label) => /^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$/.test(label)) &&
      !/(?:^|\.)(?:localhost|local|localdomain|internal|lan|home|intranet|private|corp|arpa)$/.test(host)
    ))
  );
}
