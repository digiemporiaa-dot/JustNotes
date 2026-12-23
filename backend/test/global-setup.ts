import { execFileSync } from "node:child_process";

/** Applies migrations to the disposable test database before integration tests run. */
export default function setup() {
  const url = process.env["TEST_DATABASE_URL"];
  // Locally the database tests may be skipped; in CI that would leave most of the suite silently green.
  if (!url && process.env["CI"]) {
    const message = "TEST_DATABASE_URL is required in CI: the database tests would be skipped";
    // Printed as well: vitest's start-up error output can hide the thrown message.
    console.error(message);
    throw new Error(message);
  }
  if (!url) return;
  execFileSync("npx", ["prisma", "migrate", "deploy"], {
    env: { ...process.env, DATABASE_URL: url, MIGRATE_DATABASE_URL: url },
    stdio: "pipe",
  });
}
