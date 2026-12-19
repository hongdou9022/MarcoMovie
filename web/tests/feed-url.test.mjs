import test from "node:test";
import assert from "node:assert/strict";
import { isFeedUrl } from "../worker/src/feed-url.mjs";

test("accepts HTTP(S) feed addresses with IPs and custom ports", () => {
  for (const url of [
    "https://feeds.example.org/sites.json",
    "http://example.org:80/feed",
    "https://another.example.org:443/feed?type=all",
    "http://example.org:8080/feed",
    "https://example.org:8443/feed",
    "http://203.0.113.10:8080/feed",
    "http://192.168.1.10:9000/feed",
    "http://127.0.0.1:3000/feed",
    "https://[::1]:8443/feed",
    "http://[fd00::1]:8080/feed",
    "https://[2001:db8::1]/feed",
    "http://2130706433/feed",
    "http://0x7f000001/feed",
  ]) assert.equal(isFeedUrl(url), true, url);
});

test("rejects unsafe feed addresses and redirect targets", () => {
  for (const url of [
    "http://example.org:65536/feed",
    "https://example.org:invalid/feed",
    "https://user:pass@example.org/feed",
    "https://example.org/feed#fragment",
    "https://localhost/",
    "https://service.localhost/",
    "https://service.local/",
    "https://service.internal/",
    "https://service.lan/",
    "https://intranet/",
    "file:///etc/passwd",
    null,
  ]) assert.equal(isFeedUrl(url), false, String(url));
});
