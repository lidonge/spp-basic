import "reflect-metadata";
import { Module } from "@nestjs/common";
import { NestFactory } from "@nestjs/core";
import express from "express";
import { Kysely, PostgresDialect } from "kysely";
import { Pool } from "pg";
import { Controller, rejectionStatuses, fallbackStatus } from "./controller";
import { EnvelopeController } from "./envelope-controller";
import type { Database } from "./repository";
import { Service } from "./service";
import { ProblemFilter } from "./problem";
import { preserveNumber } from "./wire";

export function openDatabase(connectionString: string, schema?: string) {
  return new Kysely<Database>({
    dialect: new PostgresDialect({
      pool: new Pool({
        connectionString,
        options: schema ? "-c search_path=" + schema : undefined,
      }),
    }),
  });
}

export async function createApp(db: Kysely<Database>, envelope = false) {
  @Module({
    controllers: envelope ? [Controller, EnvelopeController] : [Controller],
    providers: [{ provide: Service, useFactory: () => new Service(db) }],
  })
  class ApplicationModule {}

  const app = await NestFactory.create(ApplicationModule, {
    bodyParser: false,
    logger: false,
  });
  app.use(express.json({ reviver: preserveNumber }));
  app.useGlobalFilters(new ProblemFilter(rejectionStatuses, fallbackStatus));
  return app;
}

export function databaseUrl(): string {
  const url = process.env.DATABASE_URL;
  if (!url)
    throw new Error("Set DATABASE_URL to a PostgreSQL connection string.");
  return url;
}
