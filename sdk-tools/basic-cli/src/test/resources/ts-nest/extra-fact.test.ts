import { playedReadFails } from "./played-read";

playedReadFails(
  "a provider fact the consumer type lacks fails the read",
  { tag: { name: "n", color: "red" }, tags: [{ name: "t", color: "blue" }] },
  [/tag/, /color/],
);
