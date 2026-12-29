import "reflect-metadata";
import { Module, type Type } from "@nestjs/common";
import { NestFactory } from "@nestjs/core";
import express from "express";
import { Kysely, PostgresDialect } from "kysely";
import { Pool, types } from "pg";
import { readDateColumn } from "./dates";
import {
  controllers,
  envelopeControllers,
  providers,
  rejectionStatuses,
  fallbackStatus,
} from "./application";
import type { Database } from "./repository";
import { confirmingOutcomes, InfrastructureFilter } from "./infrastructure";
import { malformedJson, ProblemFilter } from "./problem";
import { preserveNumber } from "./wire";

export function openDatabase(connectionString: string, schema?: string) {
  return new Kysely<Database>({
    // A commit or rollback PostgreSQL did not confirm is an unknown outcome (503 SPP_OUTCOME_UNKNOWN).
    dialect: confirmingOutcomes(new PostgresDialect({
      pool: new Pool({
        connectionString,
        types: {
          getTypeParser(oid, format) {
            if (oid === types.builtins.DATE && format !== "binary")
              return readDateColumn;
            return types.getTypeParser(oid, format);
          },
        },
        options: schema ? "-c search_path=" + schema : undefined,
      }),
    })),
  });
}

export async function createApp(
  db: Kysely<Database>,
  envelope = false,
  testControllers: Type[] = [],
  webAssets?: string,
) {
  /* check APP indexes */
  @Module({
    controllers: envelope
      ? [...controllers, ...envelopeControllers, ...testControllers]
      : controllers,
    providers: providers(db),
  })
  class ApplicationModule {}

  const app = await NestFactory.create(ApplicationModule, {
    bodyParser: false,
    logger: false,
  });
  if (envelope && webAssets) app.use(express.static(webAssets));
  app.use(express.json({ reviver: preserveNumber }));
  app.use(malformedJson(envelope ? [...envelopeControllers, ...testControllers] : []));
  // Nest asks the filter registered last first: a business rejection never reaches the catch-all filter.
  app.useGlobalFilters(
    new InfrastructureFilter(app.getHttpAdapter()),
    new ProblemFilter(rejectionStatuses, fallbackStatus),
  );
  return app;
}

export function databaseUrl(): string {
  const url = process.env.DATABASE_URL;
  if (!url)
    throw new Error("Set DATABASE_URL to a PostgreSQL connection string.");
  return url;
}
