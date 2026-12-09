import { expect } from "vitest";
import { at, bankCase, equalFact, type Facts, vectors } from "./bank-test";

const bands = () =>
  [5, 4, 3, 2, 1].map((slot) => ({ slot, threshold: slot * 100 }));
const period = (start: number, end: number) => ({
  start: { encoded: start },
  end: { encoded: end },
  interestCalendar: { convention: "ACT" },
  normal: { amount: 650, unit: 1, days: 10 },
});
const policy = { enabled: true, mode: "2", currency: "CNY" };

bankCase("preservesAllSevenArchivedDateWindowsAndProducts", async (bank) => {
  for (const [effectiveDate, cancelDate, days, normal, agreement, from, to] of [
    [20261003, 20261007, 4, 4300, 2200, 20261003, 20261007],
    [20260901, 0, 10, 1000, 5500, 20261001, 20261011],
    [20261007, 20261101, 4, 4300, 2200, 20261007, 20261011],
    [0, 0, 0, 6500, 0, 20261001, 20261001],
    [20261101, 0, 0, 6500, 0, 20261001, 20261001],
    [20260901, 20260930, 0, 6500, 0, 20261001, 20261001],
    [20261007, 20261007, 0, 6500, 0, 20261001, 20261001],
  ]) {
    const term = { effectiveDate, cancelDate };
    const window = await bank.call("previewAgreementWindow", {
      ...period(20261001, 20261011),
      agreementTerm: term,
      agreementPolicy: policy,
    });
    equalFact(at(window, "clippedStart.encoded"), from);
    equalFact(at(window, "clippedEnd.encoded"), to);
    equalFact(
      at(
        await bank.call("previewInterestProduct", period(from, to)),
        "normal.days",
      ),
      days,
    );
    const accrued = await bank.call("previewDepositAccrual", {
      depositAccount: { interestBase: 650 },
      businessDay: { date: 20261011 },
      depositAccrualState: { lastProductDate: 20261001 },
      depositInterestPolicy: {
        normalEnabled: true,
        normalUnit: 1,
        overdraftUnit: 1,
      },
      interestCalendar: { convention: "ACT" },
      agreementTerm: term,
      agreementPolicy: policy,
      agreementBands: bands(),
    });
    equalFact(at(accrued, "depositAccrualPlan.normalDays"), 10);
    equalFact(at(accrued, "depositAccrualPlan.normalIncrement"), normal);
    equalFact(at(accrued, "depositAccrualPlan.agreementIncrement"), agreement);
  }
});

bankCase("invalidEffectiveDateIsRejectedByExplicitCheck", async (bank) => {
  const request = bank.prepare("previewDepositAccrual", {
    depositAccrualState: { lastProductDate: 20260201 },
    businessDay: { date: 20260310 },
    interestCalendar: { convention: "ACT" },
    agreementTerm: { effectiveDate: 20260230 },
    agreementBands: bands(),
  });
  const before = JSON.stringify(request.participants);
  await expect(request.execute()).rejects.toMatchObject({ code: "EE374" });
  expect(JSON.stringify(request.participants)).toBe(before);
});

bankCase(
  "switchingModeClearsPreviousBandProductsOnSameParticipants",
  async (bank) => {
    const source = (
      await vectors<{ name: string; input: Facts }>(
        "agreement-product-cases.json",
        12,
      )
    )[1];
    expect(source.name).toBe("02");
    const { decimal } = await import("../src/decimal");
    const request = bank.prepare("previewAgreementProduct", source.input);
    equalFact(at(await request.execute(), "agreementBands[0].product"), 2000);
    (request.participants.normal as Facts).amount = decimal(500);
    (request.participants.overlap as Facts).amount = decimal(500);
    Object.assign(request.participants.agreementPolicy as Facts, {
      mode: "2",
      currency: "CNY",
    });
    const result = await request.execute();
    for (const [field, value] of Object.entries({
      normalProduct: 3400,
      bandProduct: 1600,
      remainingAmount: 100,
      selectedSlot: 0,
      appliedMode: "2",
    }))
      equalFact(at(result, "agreementProduct." + field), value);
    for (const [index, expected] of [0, 400, 400, 400, 400].entries())
      equalFact(at(result, "agreementBands[" + index + "].product"), expected);
  },
);

bankCase("archivedAccrualCalendarsUnitsAndCollectionCounters", async (bank) => {
  for (const [
    balance,
    principal,
    interest,
    collection,
    from,
    date,
    convention,
    enabled,
    unit,
    agreement,
    normal,
    band,
    overdraft,
    overdraftInterest,
    normalDays,
    odDays,
    totalDays,
    interestDays,
    normalTotal,
    principalTotal,
    interestTotal,
    actual,
  ] of [
    [
      650,
      -100,
      -30,
      -40,
      20261001,
      20261011,
      "ACT",
      true,
      1,
      true,
      4300,
      2200,
      1000,
      700,
      10,
      10,
      12,
      13,
      4312,
      1007,
      709,
      3305,
    ],
    [
      100,
      -10,
      0,
      0,
      20260228,
      20260301,
      "360360",
      true,
      1,
      false,
      300,
      0,
      10,
      0,
      3,
      1,
      3,
      3,
      312,
      17,
      9,
      295,
    ],
    [
      100,
      -0.019,
      -0.005,
      -0.009,
      20261001,
      20261003,
      "ACT",
      true,
      3,
      false,
      198,
      0,
      0.02,
      0.02,
      2,
      2,
      4,
      5,
      210,
      7.02,
      9.02,
      202.98,
    ],
    [
      100,
      0,
      0,
      -0.02,
      20261001,
      20261003,
      "ACT",
      false,
      3,
      false,
      0,
      0,
      0,
      0.04,
      2,
      2,
      2,
      3,
      12,
      7,
      9.04,
      5,
    ],
  ] as const) {
    const result = await bank.call("previewDepositAccrual", {
      depositAccount: {
        interestBase: balance,
        overdraftPrincipal: principal,
        overdraftInterest: interest,
        collectionInterest: collection,
      },
      businessDay: { date },
      depositAccrualState: {
        lastProductDate: from,
        normalProduct: 12,
        overdraftProduct: 7,
        overdraftInterestProduct: 9,
        actualProduct: 5,
        overdraftDays: 2,
        overdraftInterestDays: 3,
      },
      depositInterestPolicy: {
        normalEnabled: enabled,
        normalUnit: unit,
        overdraftUnit: 0.01,
      },
      interestCalendar: { convention },
      agreementTerm: { effectiveDate: 20261003, cancelDate: 20261007 },
      agreementPolicy: { ...policy, enabled: agreement },
      agreementBands: bands(),
    });
    for (const [fact, expected] of Object.entries({
      normalIncrement: normal,
      agreementIncrement: band,
      overdraftIncrement: overdraft,
      overdraftInterestIncrement: overdraftInterest,
      normalDays,
      overdraftDays: odDays,
    }))
      equalFact(at(result, "depositAccrualPlan." + fact), expected);
    for (const [fact, expected] of Object.entries({
      lastProductDate: date,
      normalProduct: normalTotal,
      overdraftProduct: principalTotal,
      overdraftInterestProduct: interestTotal,
      actualProduct: actual,
      overdraftDays: totalDays,
      overdraftInterestDays: interestDays,
    }))
      equalFact(at(result, "depositAccrualState." + fact), expected);
  }
});
