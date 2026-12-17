# Standalone NestJS application

Use Node.js 22 LTS and PostgreSQL 16. Set `DATABASE_URL` to a PostgreSQL
connection string and apply `schema.sql` to a fresh database or schema.

```sh
npm ci
npm run build
psql "$DATABASE_URL" -v ON_ERROR_STOP=1 -f schema.sql
npm start
```

The server listens on port 8080 by default. Set `PORT` to override it.
Run `npm test` with a database account that can create isolated schemas.
When tests are generated, `vitest.config.ts` raises the vitest test and hook timeout to 30 seconds; creating a schema can exceed the 5 second default on a loaded database.
Run `npm run format` to format the generated sources and tests.

The generated `openapi.json` describes public APP resource endpoints.
Request bodies group fields by participant. Reads with additional inputs
accept POST and retain the old GET for existing clients. The participant envelope for
`.spptest` is disabled by default. Enable it with
`SPP_WEB_ENVELOPE_ENABLED=true`. Set `SPP_WEB_ASSET_DIRECTORY` to serve an
existing web client from the same server when the envelope is enabled.

This project uses LOCAL transactions on a single PostgreSQL connection per
source transaction. It requires neither a distributed coordinator nor the
S++ runtime.
