// Ephemeral, test-only publisher. Never reads production credentials.
import { generateKeyPairSync, sign } from "node:crypto";
import { artifactUrl, ABIS } from "../shared/update-policy.mjs";

export const repository = "hongdou9022/MarcoMovie";
export function signingFixture() {
  const { publicKey, privateKey } = generateKeyPairSync("rsa", { modulusLength: 3072 });
  const spki = publicKey.export({ format: "der", type: "spki" }).toString("base64");
  function envelope(payload) {
    const bytes = Buffer.from(JSON.stringify(payload));
    return {
      schema: 1, payload: bytes.toString("base64"),
      signature: sign("sha256", bytes, privateKey).toString("base64"),
    };
  }
  return { spki, privateKey, envelope };
}

export function release(platform, build, channel = "stable", options = {}) {
  const minOS = { ios: 15, windows: 10 }[platform] ?? 23;
  const versionName = "1.0." + build;
  const r = { platform, channel, build, minOS, versionName, notes: "修复播放\n支持平板 🎬", artifacts: {} };
  for (const abi of options.abis || ABIS[platform]) {
    const url = artifactUrl(options.repo || repository, r, abi);
    r.artifacts[abi] = platform === "ios" ? { url } : { url, size: 1024, sha256: "a".repeat(64) };
  }
  return r;
}
export function payload(serial = 1, releases = [
  release("android-mobile", 100), release("android-tv", 102), release("windows", 80), release("ios", 155),
  release("android-tv", 103, "preview", { abis: ["arm64-v8a"] }),
]) {
  const issuedAt = Date.now() - 60000;
  return { schema: 1, repository, serial, issuedAt, expiresAt: issuedAt + 86400000, releases };
}
