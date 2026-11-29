# SPP_ORDER_TIF_LITERAL

## Rule

When the time in force is known when the service is written, `tif` takes a literal. Only `gtc` (good till cancel) and `ioc` (immediate or cancel) exist. Fill-or-kill and post-only are not supported; spell the choice as an enum value when it comes from the request and let the engine refuse unsupported members.

## Example

```spp
tif: ioc;
```

Rejected: `tif: fok;`.
