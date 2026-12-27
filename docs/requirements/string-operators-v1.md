# String operators, version 1

Maintainer decision dated 2026-12-06: SPP has no string function library. Text
is handled with operators. Applies CORE-1 in revision 1 of the public extension
requirements. Extends [string and enum ordering v1](string-enum-ordering-v1.md).

| Form | Result | Meaning |
|---|---|---|
| `a + b` | String | Concatenation. One side must be a String; the other may be a String, a number or a char. Numbers convert as in Java (`BigDecimal.toString`, which keeps the scale and can use exponent notation). A null operand contributes nothing. |
| `a < b` (also `<=`, `>`, `>=`) | boolean | Unchanged: code point order after padding with spaces; APP `collation`. A null operand that is not BLANK under the APP policy rejects with `SPP_TEXT_NULL`. |
| `a ~= b` | boolean | `==` after folding ASCII `A-Z` to `a-z`. Other characters compare unchanged. Null handling is the same as `==`. |
| `s.length` | int | Number of Unicode code points. Null is 0. |
| `s.isAsciiDigits` | boolean | True only for one or more ASCII digits (`0` through `9`). Leading zeros are allowed. Null, empty text, signs, whitespace, decimal points and non-ASCII digits fail the check. |
| `s.isDigital` | boolean | True exactly for the ASCII form `-?d+(.d+)?`: no spaces, `+`, exponent or grouping. Null and empty text are false. |
| `s.lower`, `s.upper` | text | Converts the ASCII letters A-Z to a-z (`lower`) or a-z to A-Z (`upper`); every other character, including accented letters, ß and Chinese, is unchanged. Consistent with `a ~= b`, which folds ASCII case only. A null text is the empty text, as for `s.length`. |
| `#s` | number | The exact decimal value of the text, with the written fraction digits as its scale. It takes part in arithmetic directly: `#s + 10`, `#a * #b`. `#` binds tighter than arithmetic. When the text is not `isDigital`, the scenario is rejected with `SPP_TEXT_NOT_NUMBER`. An integer target (`short`, `int`, `long`, `BigInteger`) of an expression that uses `#` rejects a fractional value with the same code. Use `floor()` for integer division. |
| `s<i>` | String | The code point at index i, as a String of length 1. |
| `s<i:j>`, `s<i:>`, `s<:j>` | String | Code points from i inclusive to j exclusive; omitted bounds mean the start or the end. |
| `a in b` | boolean | When b is a String: a is a contiguous part of b (`""` is part of every text). When b is an array of numbers, Strings, chars or enums: some element equals a (numbers by value). A null String is `""`; a null array has no members. |

Indexes are zero-based Unicode code point positions and must be integers. When
`0 <= i < length` (for `s<i>`) or `0 <= i <= j <= length` (for `s<i:j>`) does
not hold, the scenario is rejected with `SPP_TEXT_RANGE`. Indexes are never
clipped or counted from the end. No operator depends on the default Locale.

A substring follows a primary expression: a name, a literal, a call or a
parenthesised expression. Its bounds are additive arithmetic (`+ - * / %`,
signs, `#`, names, literals); anything else goes in parentheses. As a result,
`a < b && c > -1` and `x ? a < b : c > d` stay comparisons. Where both
readings parse (`s<i> + t`), the substring is chosen: the other reading would
order a boolean, which SPP rejects. The lexer reads `>=` and `==` greedily, so
write a space in `s<i> == t`. `in` is a contextual word and stays available as
a name.

String operators belong to ordinary calculations, checks and scenario
conditions. They are compile errors in quantum transfer amounts, quantum
services and APP expressions. Hosted QService calculates do not generate them.

Rejections are raised through `com.servpp.service.runtime.TextRejection`, a
framework rollback signal that carries the code as its failure code.

Lint: `SPP_TEXT_NUMBER_UNGUARDED` warns when `#s` is not guarded by
`s.isDigital` or `s.isAsciiDigits` (a domain `require`, an earlier `require`, an enclosing `if`,
the left side of `&&` or the condition of `?:`). `SPP_TEXT_DECIMAL_CONCAT`
warns when a BigDecimal is concatenated. `SPP_DISPLAY_CONCAT` is unchanged.
The former TEXT-1 calls `isAsciiDigits(s)` and `parseUnsignedInteger(s)` still report `SPP_LEGACY_SYNTAX`.

The language tests cover the grammar cases and the type rules. The generation
tests compile and execute generated Java, including the rejection codes and
code-point indexing. The runtime tests cover the lexical boundaries.
