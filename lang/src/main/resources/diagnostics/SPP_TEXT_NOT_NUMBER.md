# SPP_TEXT_NOT_NUMBER

`#text` met text that is not a number, or an integer target received a fraction.

`#text` accepts exactly the ASCII form `-?digits(.digits)?`: no spaces, no `+`, no exponent, no grouping, no other digit scripts. Null and empty text are not numbers. When the result goes into an `int`, `long`, `short` or `BigInteger` target, a value with a nonzero fraction is not a number of that type. Guard with `require(text.isDigital, CODE);` to return a business code. The scenario is rejected and its changes are rolled back; no Java exception reaches the caller.
