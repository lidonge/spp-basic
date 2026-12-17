import { defineConfig } from "vitest/config";

export default defineConfig({
  test: {
    // Each case builds and drops a full schema. Concurrent DROP SCHEMA CASCADE
    // can exhaust PostgreSQL's shared lock table on hosts with many CPUs.
    maxWorkers: 4,
    // Schema creation can exceed the 5 second Vitest default on a loaded database.
    testTimeout: 30000,
    hookTimeout: 30000,
  },
});
