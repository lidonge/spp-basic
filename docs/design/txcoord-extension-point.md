# Native transaction coordinator generation

Revision 1 implements CORE-1 and EXT-4 (revision 1) and EXT-5 (revision 2)
of [the extension contracts](../../EXTENSION-CONTRACTS.md) for the native
Java target. A provider previously had to hide a PHY setting during generation
and edit finished Java files. Both operations made correctness depend on the
layout of generated source.

* **Selection.** An existing `GeneratorArtifactHook` may claim an explicit
  non-native PHY transaction coordinator through `transactionCoordinator`.
  It receives immutable deployment facts. Only the claimed selector is
  omitted from the local catalog. Other diagnostics remain in force. An
  unknown selector, competing claims or a claim without a staged service
  fails generation.
* **Execution.** For each staged transaction the provider selects a typed
  application resource and a static Java method from the deployment service
  name, zero-based boundary ordinal, propagation and ordered stage modes.
  The method receives the resource, stable `service#ordinal` key, propagation,
  participants and the generated `LocalBlocks.Stage...`. Basic still emits
  every stage body, including resource checks, bounds and roles. Reject
  unsupported plans before submitting any work. The provider owns recovery
  and must supply database and restart evidence.
* **Wiring.** The generated application creates each distinct typed resource
  once on wired boot, from the provider's Java expression. Each scenario
  receives only its selected resources by constructor. One claimed PHY
  backend per application can select different resources per transaction.
  The generated main installs the application using
  its resolved JDBC source and closes it on shutdown. Unwired construction
  for inspecting signatures starts no resource. Ambiguous wiring fails generation.

Selection runs during generation only. Changing deployment requires regeneration.
Without a claim, the existing Community emission paths produce the same bytes,
including local staged execution, constructors, entry points and source maps.
No provider imports, runtime discovery or distributed implementation enter
Community output. Verify by generating the gate demos with both compilers using
identical inputs and comparing all files recursively.
