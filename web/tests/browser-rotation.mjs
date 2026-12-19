import assert from "node:assert/strict";

// Exercises the production Vue UI in two tabs of the same disposable Edge
// context. Expire only the synthetic admin web access; retain its valid refresh.
export async function checkBrowserRotation({page, root, db, check}) {
  const context = page.context();
  const second = await context.newPage();
  let rotations = 0;
  const count = request => {
    if (new URL(request.url()).pathname === "/api/v2/auth/refresh") rotations++;
  };
  context.on("request", count);
  try {
    await second.goto(root.href);
    await second.getByRole("heading", { name: "影视站" }).waitFor();
    assert.equal(rotations, 0, "opening a tab with valid access must not rotate");
    const expired = await db.prepare(`UPDATE sessions SET access_until=0
      WHERE revoked=0 AND device_id IS NULL AND user_id=(SELECT id FROM users WHERE username='admin_test')`).run();
    assert.equal(expired.meta.changes, 1, "exactly the active test admin browser session");
    const catalog = p => p.waitForResponse(r =>
      new URL(r.url()).pathname === "/api/v2/catalog" && r.status() === 200);
    await Promise.all([
      catalog(page), catalog(second),
      page.locator('[data-page="feeds"]').click(),
      second.locator('[data-page="feeds"]').click(),
    ]);
    assert.equal(rotations, 1, "tabs must share one rotation");
    await page.getByRole("heading", { name: "采集来源", exact: true }).waitFor();
    await second.getByRole("heading", { name: "采集来源", exact: true }).waitFor();
    check(true, "two tabs reuse active access and coordinate one refresh after expiry");
  } finally {
    context.off("request", count);
    await second.close();
  }
}
