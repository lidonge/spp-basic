import { randomUUID } from "node:crypto";
import { expect } from "vitest";
import { at, bankCase, equalFact } from "./bank-test";
import { defaultParticipants } from "./fixture-defaults";
import { accountInputs, deposit, reversal } from "./inputs";

bankCase(
  "appHttpBoundaryProjectsHeadersAndGuardsRepeatedUiRequests",
  async (bank) => {
    await bank.open();
    const homepage = await fetch(bank.test.address + "/");
    expect(homepage.status).toBe(200);
    const html = await homepage.text();
    expect(html).toContain("Deposit Operations");
    expect(html).toContain('lang="en-US"');
    expect(html).toContain("USD — US dollars");

    const cookie = "spp-client=" + randomUUID();
    const post = (
      scene: string,
      input: Record<string, unknown>,
      serial: string,
    ) =>
      fetch(bank.test.address + "/api/bankdeposit." + scene, {
        method: "POST",
        headers: {
          Cookie: cookie,
          "X-SPP-Request-Serial": serial,
          "Content-Type": "application/json",
        },
        body: JSON.stringify(defaultParticipants("bankdeposit", scene, input)),
      });
    const payment = {
      ...deposit(100),
      AppHeader: {
        callerId: "UNTRUSTED",
        callMode: "LOCAL",
        requestSerialNumber: "UNTRUSTED",
      },
    };
    const first = await post("depositCash", payment, "HTTP-DEPOSIT");
    const duplicate = await post("depositCash", payment, "HTTP-DEPOSIT");
    expect(first.status).toBe(200);
    expect(duplicate.status).toBe(200);
    const a: unknown = await first.json();
    const b: unknown = await duplicate.json();
    equalFact(at(a, "replayed"), false);
    equalFact(at(b, "replayed"), true);
    equalFact(at(a, "participants.AppHeader.callMode"), "REMOTE");
    equalFact(
      at(a, "participants.AppHeader.requestSerialNumber"),
      "HTTP-DEPOSIT",
    );
    expect(at(a, "participants.AppHeader.callerId")).toMatch(/^browser:/);
    const number = at(a, "participants.cashDepositAgreement.depositNumber");
    equalFact(at(b, "participants.cashDepositAgreement.depositNumber"), number);
    const changed = await post(
      "depositCash",
      {
        ...payment,
        depositFeeParty: {
          ...payment.depositFeeParty,
          customerNumber: "CHANGED",
        },
      },
      "HTTP-CHANGED",
    );
    expect(changed.status).toBe(400);
    equalFact(at(await changed.json(), "error"), "REQUEST_ID_REUSED");
    equalFact(at(await bank.balances(), "depositAccount.interestBase"), 100);

    const read = await post("readDepositAccount", accountInputs(), "HTTP-READ");
    expect(read.status).toBe(200);
    equalFact(
      at(await read.json(), "participants.depositAccount.interestBase"),
      100,
    );
    const inverse = await post(
      "reverseCash",
      reversal(number, 20261007),
      "HTTP-REVERSE",
    );
    const inverseReplay = await post(
      "reverseCash",
      reversal(number, 20261007),
      "HTTP-REVERSE",
    );
    expect(inverse.status).toBe(200);
    expect(inverseReplay.status).toBe(200);
    equalFact(at(await inverseReplay.json(), "replayed"), true);
    equalFact(at(await bank.balances(), "depositAccount.interestBase"), 0);

    const hidden = await fetch(
      bank.test.address + "/api/bankdeposit.findDepositAccount",
      { method: "POST" },
    );
    expect(hidden.status).toBe(404);
  },
);
