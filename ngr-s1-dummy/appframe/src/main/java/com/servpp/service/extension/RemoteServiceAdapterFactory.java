package com.servpp.service.extension;

import com.servpp.service.runtime.PhysicalRuntimeCatalog;
import com.servpp.service.runtime.RemoteServiceAdapter;

/**
 * Supplies a PHY {@code remote} adapter that Basic does not implement itself. Basic builds {@code httpJson},
 * {@code openApiClient} and the object-repository adapters; any other adapter name is offered to the factories found
 * through {@link java.util.ServiceLoader} before the catalog-only placeholder is used.
 */
public interface RemoteServiceAdapterFactory {
    /** The PHY adapter name this factory implements. */
    String adapterName();

    RemoteServiceAdapter create(PhysicalRuntimeCatalog.RemoteAdapter adapter);
}
