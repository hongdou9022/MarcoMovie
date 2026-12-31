import { Hono } from "hono";
import { type AppEnv, type Environ, type Job, Fault, noStore } from "./common";
import { backupRoutes } from "./backup";
import { checkUpdates, updateRoutes } from "./updates";
import { authRoutes } from "./auth";
import {libraryRoutes} from "./library/routes";
import {maintainLibrary} from "./library/maintenance";
import {capabilities} from "./library/service";
import {LibraryFault} from "./library/model";
import { clientRoutes, expire } from "./clients";
import { mediaSettingsRoutes } from "./media-settings";
import { driveQrRoutes } from "./drive-qr";
import { driveSettingsRoutes } from "./drive-settings";
import { subscriptions } from "./subscriptions";
import { compensate } from "./publishing";
import { cleanupObjects } from "./catalog-storage";
import { daily, feedRoutes, runFetch } from "./feeds";
export { PublishCoordinator } from "./publishing";
const app = new Hono<AppEnv>();
app.use("*", async (c, next) => {
  c.set("requestId", crypto.randomUUID());
  await next();
  c.res = new Response(c.res.body, c.res);
  noStore(c.res);
  c.header("X-Request-Id", c.get("requestId"));
});
app.get("/health", (c) => c.json({ service: "cloudtv", contract: "2.0.0" }));
authRoutes(app);
subscriptions(app);
feedRoutes(app);
backupRoutes(app);
clientRoutes(app);
mediaSettingsRoutes(app);
updateRoutes(app);
driveSettingsRoutes(app);
driveQrRoutes(app);
libraryRoutes(app);
app.get("/api/v2/me/capabilities", async (c) =>
  c.json({
    version: 2,
    managedSubscription: true,
    danmu: false,
    ...await capabilities(c),
  }),
);
app.get("/", (c) =>
  c.env.ASSETS.fetch(new Request(new URL("/index.html", c.req.url))),
);
app.get("/assets/*", (c) => c.env.ASSETS.fetch(c.req.raw));
app.notFound((c) =>
  c.json({ error: "not_found", requestId: c.get("requestId") }, 404),
);
app.onError((e, c) => {
  let status = e instanceof Fault ? e.status : 500,
    code = e instanceof Fault ? e.code : "internal";
  if (String(e).includes("cloudtv_mode_guard")) {
    status = 409;
    code = "conflict";
  } else if (String(e).includes("cloudtv_catalog_guard")) {
    status = 409;
    code = "catalog_changed";
  } else if (String(e).includes("last_admin")) {
    status = 409;
    code = "last_admin";
  } else if (String(e).includes("UNIQUE constraint")) {
    status = 409;
    code = "conflict";
  }
  return c.json({ error: code, requestId: c.get("requestId"), ...(e instanceof LibraryFault?e.details:{}) }, status as any);
});
export default {
  fetch: app.fetch,
  async scheduled(
    controller: ScheduledController,
    env: Environ,
    ctx: ExecutionContext,
  ) {
    ctx.waitUntil(
      controller.cron === "0 16 * * *"
        ? Promise.all([daily(env, controller.scheduledTime), cleanupObjects(env, controller.scheduledTime)])
        : Promise.all([
            compensate(env),
            checkUpdates(env),
            maintainLibrary(env,controller.scheduledTime),
            expire(env.DB, controller.scheduledTime),
          ]),
    );
  },
  async queue(batch: MessageBatch<Job>, env: Environ) {
    for (const m of batch.messages) {
      try {
        if (m.body.kind === "fetch") await runFetch(env, m.body.id);
        m.ack();
      } catch {
        m.retry({ delaySeconds: 30 });
      }
    }
  },
};
