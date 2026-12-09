import { createApp, databaseUrl, openDatabase } from "./bootstrap";

async function main() {
  const db = openDatabase(databaseUrl());
  const app = await createApp(
    db,
    process.env.SPP_WEB_ENVELOPE_ENABLED === "true",
    [],
    process.env.SPP_WEB_ASSET_DIRECTORY,
  );
  app.enableShutdownHooks();
  app.getHttpServer().once("close", () => void db.destroy());
  await app.listen(Number(process.env.PORT ?? 8080));
}

main().catch((error) => {
  console.error(error);
  process.exitCode = 1;
});
