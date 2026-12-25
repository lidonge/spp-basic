import { playedReadFails } from "./played-read";

playedReadFails(
  "a stored code that is only the name of a consumer constant fails the read",
  { kind: "F" },
  [/\bF\b/, /Kind/],
);
