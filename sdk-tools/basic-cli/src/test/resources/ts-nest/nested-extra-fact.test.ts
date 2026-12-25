import { playedReadFails } from "./played-read";

playedReadFails(
  "a provider fact the consumer nested type lacks fails the read",
  { tag: { name: "n", inner: { a: "x", extra: "y" } }, tags: [] },
  [/extra/, /Inner/],
);
