# SPP_TEXT_NUMBER_UNGUARDED

Guard `#text` with `text.isDigital` for decimals or `text.isAsciiDigits` for digits only so that bad input gets your own rejection code.

`#text` rejects the scenario with the system code `SPP_TEXT_NOT_NUMBER` when the text is not a strict decimal number. To return a business code instead, first write `require(text.isDigital, YOUR_CODE);` in this service or in a check service of the domain. A guard also counts when it is an enclosing `if (text.isDigital)`, the left side of `&&`, or the condition of `?:`.

```spp
atomic check validPercentage(Pct) { require(Pct.text.isDigital, RejectionCode.INVALID_PERCENTAGE); }
atomic calculate applyPercentage(Pct) { Pct.amount = (Pct.base * #Pct.text / 100).ceil; }
```
