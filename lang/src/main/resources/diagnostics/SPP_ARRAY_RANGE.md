# SPP_ARRAY_RANGE

An array position lies outside the array.

`a[i]` needs an integer `i` with `0 <= i < a.length`. There are no negative positions and nothing is clipped. Test the length first, for example `a.length > i && a[i].amount > 0` (`&&` stops before the position is read). A boolean expression in the brackets is a filter (`a[status == OPEN]`), an integer expression is a position. The scenario is rejected and rolled back.
