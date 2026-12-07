# SPP_TEXT_RANGE

A substring index lies outside the text.

`s<i>` needs `0 <= i < s.length`; `s<i:j>` needs `0 <= i <= j <= s.length`. Indexes count Unicode code points and must be integers. There are no negative indexes and nothing is clipped. Test the length first, for example `s.length >= 3 && s<:3> == PREFIX` (`&&` stops before the substring when the text is shorter). The scenario is rejected and rolled back.
