package com.servpp.service.repository;

/**
 * A generated service that takes runtime resources when it is installed (NGR). The generator emits {@code sppWire}
 * with exactly the resources the service's APP rules need (repository writes, repository reads, snapshot writes,
 * query bindings); the runtime calls it once and never wraps or decorates the service.
 */
public interface GeneratedWiring {
    void sppWire(ServiceWiring wiring);
}
