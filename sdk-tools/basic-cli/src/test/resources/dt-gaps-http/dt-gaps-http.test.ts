import { expect, test } from "vitest";
import { databaseCase } from "./test/database-case";

// The answer to a missing participant in the middle of a path (PARTICIPANT_MISSING) and to a Date in a request that is
// not a calendar day written YYYY-MM-DD (SPP_DATE_INVALID): the envelope route answers 400 {"error": code}, the APP
// routes and the derived resource route (POST /rows) problem+json 400 (the fixture declares no status and no fallback).
async function post(address: string, path: string, body: string) {
  const reply = await fetch(address + path, { method: "POST", headers: { "content-type": "application/json" }, body });
  return { status: reply.status, type: reply.headers.get("content-type") ?? "", text: await reply.text() };
}

let serial = 0;
const code = () => "c" + serial++;
const BAD_DAYS = ['"2026-02-30"', '"2026-2-3"', '"2026-12-10T00:00:00Z"', "20261210", "[2026,12,10]", '""', '"+2026-12-10"'];

function noJvmText(text: string) {
  for (const jvm of ["NullPointer", "Cannot invoke", "TypeError", "Cannot read"]) expect(text).not.toContain(jvm);
}

async function envelope(address: string, path: string, body: string, wanted: string) {
  const reply = await post(address, path, body);
  expect(reply.status, `${path} ${body} ${reply.text}`).toBe(400);
  expect(JSON.parse(reply.text).error, reply.text).toBe(wanted);
  noJvmText(reply.text);
}

async function problem(address: string, path: string, body: string, wanted: string) {
  const reply = await post(address, path, body);
  expect(reply.status, `${path} ${body} ${reply.text}`).toBe(400);
  expect(reply.type).toContain("application/problem+json");
  expect(JSON.parse(reply.text)).toMatchObject({ code: wanted, status: 400, title: "Business rejection" });
  noJvmText(reply.text);
}

test("a missing participant is rejected on every route", async () => {
  await databaseCase(async (t) => {
    await envelope(t.address, "/api/gaps.open", JSON.stringify({ row: { code: code() } }), "PARTICIPANT_MISSING");
    await problem(t.address, "/rows", JSON.stringify({ row: { code: code() } }), "PARTICIPANT_MISSING");
    await problem(t.address, "/gaps/place", JSON.stringify({ code: code() }), "PARTICIPANT_MISSING");
    await envelope(t.address, "/api/gaps.peek", JSON.stringify({ row: { code: code() } }), "PARTICIPANT_MISSING");
    await problem(t.address, "/gaps/peek", JSON.stringify({ code: code() }), "PARTICIPANT_MISSING");
  }, false, "gaps");
});

test("a rejected request stores nothing and an owner is accepted", async () => {
  await databaseCase(async (t) => {
    await envelope(t.address, "/api/gaps.open", JSON.stringify({ row: { code: "keep" } }), "PARTICIPANT_MISSING");
    const again = await post(t.address, "/api/gaps.open", JSON.stringify({ row: { code: "keep", owner: { code: "o", rank: 3 } } }));
    expect(again.status, again.text).toBe(200);
    expect(JSON.parse(again.text).participants.row.level, again.text).toBe(3);
  }, false, "gaps");
});

test("a bad Date is refused on every route", async () => {
  await databaseCase(async (t) => {
    for (const day of BAD_DAYS) {
      await envelope(t.address, "/api/gaps.stamp", `{"row":{"code":"${code()}","day":${day}}}`, "SPP_DATE_INVALID");
      await problem(t.address, "/rows", `{"row":{"code":"${code()}","day":${day}}}`, "SPP_DATE_INVALID");
      await problem(t.address, "/gaps/day-body", `{"code":"${code()}","day":${day}}`, "SPP_DATE_INVALID");
    }
    for (const day of ["2026-02-30", "2026-2-3", "20261210", "abc"]) {
      await problem(t.address, `/gaps/day-path/${day}`, JSON.stringify({ code: code() }), "SPP_DATE_INVALID");
      await problem(t.address, `/gaps/day-query?day=${day}`, JSON.stringify({ code: code() }), "SPP_DATE_INVALID");
    }
  }, false, "gaps");
});

test("a good Date and no Date are accepted", async () => {
  await databaseCase(async (t) => {
    const good = await post(t.address, "/gaps/day-body", JSON.stringify({ code: code(), day: "2026-12-10" }));
    expect(good.status, good.text).toBe(200);
    expect(JSON.parse(good.text).day, good.text).toBe("2026-12-10");
    for (const body of [{ code: code() }, { code: code(), day: null }]) {
      const reply = await post(t.address, "/gaps/day-body", JSON.stringify(body));
      expect(reply.status, reply.text).toBe(200);
    }
    const viaPath = await post(t.address, "/gaps/day-path/2024-02-29", JSON.stringify({ code: code() }));
    expect(viaPath.status, viaPath.text).toBe(200);
    const viaQuery = await post(t.address, "/gaps/day-query?day=2026-12-10", JSON.stringify({ code: code() }));
    expect(viaQuery.status, viaQuery.text).toBe(200);
    const viaEnvelope = await post(t.address, "/api/gaps.stamp", JSON.stringify({ row: { code: code(), day: "2026-12-10" } }));
    expect(viaEnvelope.status, viaEnvelope.text).toBe(200);
    expect(JSON.parse(viaEnvelope.text).participants.row.day, viaEnvelope.text).toBe("2026-12-10");
    const derived = await post(t.address, "/rows", JSON.stringify({ row: { code: code(), day: "2026-12-10" } }));
    expect(derived.status, derived.text).toBe(201);
  }, false, "gaps");
});
