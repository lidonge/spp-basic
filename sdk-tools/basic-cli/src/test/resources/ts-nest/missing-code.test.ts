import { playedReadFails } from "./played-read";

playedReadFails(
  "a code the consumer enum lacks fails the read",
  { kind: "F" },
  [/kind/, /Kind/, /\bF\b/],
);
