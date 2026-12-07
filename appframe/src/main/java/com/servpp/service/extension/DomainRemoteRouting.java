package com.servpp.service.extension;

import com.servpp.service.Service;
import com.servpp.service.repository.BlankReadKeys;

import java.lang.reflect.Type;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * Multi-process routing of atomic services between APP applications ({@code domainRoute}, {@code domainRpcToken}).
 * Open Basic routes every domain in the same process; spp-distributed supplies this SPI to call domains deployed in
 * other processes. Found through {@link java.util.ServiceLoader}.
 */
public interface DomainRemoteRouting {
    /**
     * Configures the routes of one application; {@code physical} holds the PHY properties of every source domain.
     * Called once per application start, before services run.
     */
    void configure(Properties application, String prefix, List<String> domains, Map<String, Properties> physical);

    /** Whether {@code domain} is deployed in another process. */
    boolean isRemote(String domain);

    /** Executes one atomic provider in its remote process and returns the participants it changed. */
    Object[] invoke(String qualifiedService, Service prototype, Object[] participants, Type[] types,
                    BlankReadKeys.Intent blankKeys);

    /** Checks the deployment contract and readiness of every remote peer (provider applications start first). */
    void verifyPeers();
}
