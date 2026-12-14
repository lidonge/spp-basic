# SPP_SINK_PHY_UNSUPPORTED

## Rule

An APP sink binding (`pushdown C to P`, `push group G`, or a `hosted.*` key) is compiled against a PHY that the sink
does not support: quantum system `UNIFIED_STORE` (central quantum store), quantum system `TCC`, transaction mode `TCC`,
a `tccObjectStore` quantum store, or a pushed service whose transaction mode is TCC. This is an error.

## Review rationale

Platform sink libraries, such as the QService order-book pushdown, do not promise to work under every PHY
(S-1205-4). A central quantum store or TCC settlement commits quanta outside the hosted lane, so the sink would
silently take another path. Sinks run on the QService hosted lane (`quantum { system: UNIFIED_SERVICE; ... }`) or a
single-process LOCAL store. The message names the APP key and the PHY.

Pushdown completeness is checked with it: every quantum update that shares a pushed group's state, and every
scheduled service with its trigger, must be in the same push group (`PUSH_GROUP_STRUCTURE_HOME`,
`PUSH_GROUP_SCHEDULE_HOME`, always errors); a hosted pool read needs a pushdown declaration (`SPP_PUSHDOWN_REQUIRED`).

## Fix

Remove the sink binding from the APP of this environment, or deploy the domain on a supported PHY.
