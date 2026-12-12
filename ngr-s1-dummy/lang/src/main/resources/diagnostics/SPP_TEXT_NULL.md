# SPP_TEXT_NULL

A String ordering (`<`, `<=`, `>`, `>=`) met a null operand.

Ordering compares text padded with spaces. A null only counts as blank when it is compared with `BLANK` and the APP BLANK read policy treats null as blank. Supply the value, or test for it first with `s == null` or `s == BLANK`. The scenario is rejected and rolled back.
