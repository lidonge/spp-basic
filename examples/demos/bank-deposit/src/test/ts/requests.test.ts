import { expect } from "vitest";
import { at, bankCase, equalFact } from "./bank-test";
import { deposit, reversal } from "./inputs";

const numberOf = (reply: unknown) =>
  at(reply, "cashDepositAgreement.depositNumber");

bankCase(
  "reusedRequestSerialWithChangedFactsIsTechnicalRejection",
  async (bank) => {
    await bank.open();
    await bank.remote(
      "depositCash",
      deposit(100),
      "BANK-CLIENT",
      "REUSED-SERIAL",
    );
    await expect(
      bank.remote("depositCash", deposit(200), "BANK-CLIENT", "REUSED-SERIAL"),
    ).rejects.toMatchObject({ code: "REQUEST_ID_REUSED" });
    equalFact(at(await bank.balances(), "depositAccount.interestBase"), 100);
  },
);

for (const reversing of [false, true]) {
  const name = reversing
    ? "concurrentRemoteReversalsReturnOneReceiptAfterCompletion"
    : "concurrentRemoteCopiesDoNotExecuteTwiceAndReplayAfterCompletion";
  bankCase(name, async (bank) => {
    await bank.open();
    const scene = reversing ? "reverseCash" : "depositCash";
    const input = reversing
      ? reversal(
          numberOf(await bank.call("depositCash", deposit(100))),
          20261007,
        )
      : deposit(100);
    const dispatch = () =>
      bank.remote(scene, input, "BANK-CLIENT", "CONCURRENT-REQUEST");
    const copies = await Promise.allSettled([dispatch(), dispatch()]);
    expect(
      copies.some(
        (result) => result.status === "fulfilled" && !result.value.replayed,
      ),
    ).toBe(true);
    const replies = [];
    for (const copy of copies) {
      if (copy.status === "fulfilled") replies.push(copy.value);
      else {
        expect(copy.reason).toMatchObject({ code: "REQUEST_IN_PROGRESS" });
        const retry = await dispatch();
        expect(retry.replayed).toBe(true);
        replies.push(retry);
      }
    }
    const receipt = reversing
      ? "cashReversalAgreement.reversalNumber"
      : "cashDepositAgreement.depositNumber";
    const info = reversing
      ? "cashReversalAgreement.resultInfo"
      : "cashDepositAgreement.resultInfo";
    expect(at(replies[0].reply, receipt)).toEqual(
      at(replies[1].reply, receipt),
    );
    expect(at(replies[0].reply, info)).toEqual(at(replies[1].reply, info));
    expect(at(replies[0].reply, info + ".status")).toBe("SUCCEEDED");
    equalFact(
      at(await bank.balances(), "depositAccount.interestBase"),
      reversing ? 0 : 100,
    );
    if (reversing) {
      const stored = await bank.call("readCashReversal", {
        cashReversalAgreement: {
          reversalNumber: at(replies[0].reply, receipt),
        },
      });
      expect(at(stored, "cashReversalPostingLines")).toHaveLength(8);
      expect(
        await bank.test.db.selectFrom("CASH_REVERSALS").selectAll().execute(),
      ).toHaveLength(1);
    }
  });
}

bankCase(
  "localCallsAreNotDeduplicatedByRepeatedTransportHeaders",
  async (bank) => {
    await bank.open();
    const input = {
      ...deposit(100),
      AppHeader: {
        callerId: "CLAIMED-CLIENT",
        requestSerialNumber: "REPEATED",
        callMode: "REMOTE",
        callOrigin: "USER",
      },
    };
    const first = await bank.prepare("depositCash", input).execute();
    const second = await bank.prepare("depositCash", input).execute();
    expect(numberOf(first)).not.toEqual(numberOf(second));
    equalFact(at(await bank.balances(), "depositAccount.interestBase"), 200);
  },
);

bankCase(
  "remoteDepositReplayReturnsOriginalReceiptWithoutDuplicatingFunds",
  async (bank) => {
    await bank.open();
    const first = await bank.remote(
      "depositCash",
      deposit(100),
      "BANK-CLIENT",
      "DEPOSIT-001",
    );
    const replay = await bank.remote(
      "depositCash",
      deposit(100),
      "BANK-CLIENT",
      "DEPOSIT-001",
    );
    expect(first.replayed).toBe(false);
    expect(replay.replayed).toBe(true);
    expect(numberOf(first.reply)).toEqual(numberOf(replay.reply));
    equalFact(at(await bank.balances(), "depositAccount.interestBase"), 100);
  },
);

bankCase(
  "remoteReversalReplayDoesNotRepeatReversalOrAccountingLines",
  async (bank) => {
    await bank.open();
    const paid = await bank.call("depositCash", deposit(100));
    const input = reversal(numberOf(paid), 20261007);
    const first = await bank.remote(
      "reverseCash",
      input,
      "BANK-CLIENT",
      "REVERSAL-001",
    );
    const replay = await bank.remote(
      "reverseCash",
      input,
      "BANK-CLIENT",
      "REVERSAL-001",
    );
    expect(replay.replayed).toBe(true);
    const reversalNumber = at(
      first.reply,
      "cashReversalAgreement.reversalNumber",
    );
    expect(at(replay.reply, "cashReversalAgreement.reversalNumber")).toEqual(
      reversalNumber,
    );
    const saved = await bank.call("readCashReversal", {
      cashReversalAgreement: { reversalNumber },
    });
    expect(at(saved, "cashReversalPostingLines")).toHaveLength(8);
    equalFact(at(await bank.balances(), "depositAccount.interestBase"), 0);
  },
);

bankCase(
  "identicalSerialsFromDifferentCallersAreIndependentRequests",
  async (bank) => {
    await bank.open();
    const first = await bank.remote(
      "depositCash",
      deposit(100),
      "BANK-A",
      "SAME-SERIAL",
    );
    const second = await bank.remote(
      "depositCash",
      deposit(100),
      "BANK-B",
      "SAME-SERIAL",
    );
    expect(second.replayed).toBe(false);
    expect(numberOf(first.reply)).not.toEqual(numberOf(second.reply));
    equalFact(at(await bank.balances(), "depositAccount.interestBase"), 200);
  },
);
