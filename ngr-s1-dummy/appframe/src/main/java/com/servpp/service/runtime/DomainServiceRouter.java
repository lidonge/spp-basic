package com.servpp.service.runtime;

import com.servpp.service.Service;
import com.servpp.service.extension.DistributedExtensions;
import com.servpp.service.extension.DomainRemoteRouting;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Deployment-driven routing of atomic services, independent of business participant syntax. Open Basic runs every
 * APP application domain in the same process; a domain deployed in another process ({@code domainRoute},
 * {@code domainRpcToken}) needs the multi-process routing of spp-distributed ({@link DomainRemoteRouting}).
 */
public final class DomainServiceRouter {
    private static final Map<String,Service> PROTOTYPES = new ConcurrentHashMap<>();
    private static final ThreadLocal<Map<String,AtomicInteger>> CALLS = ThreadLocal.withInitial(ConcurrentHashMap::new);
    private static final ThreadLocal<String> CALL_SITE = new ThreadLocal<>();
    private static volatile boolean ready = true;
    /** The multi-process routing of the configured application; null when every domain is in this process. */
    private static volatile DomainRemoteRouting remote;
    private DomainServiceRouter() { }

    /** The generated service catalog of one domain. */
    public static Properties catalog(String domain) {
        Properties values = new Properties();
        try (var input = DomainServiceRouter.class.getResourceAsStream("/META-INF/spp/domains/"+domain+"/services.properties")) {
            if (input == null) throw new IllegalStateException("DOMAIN_SERVICE_CATALOG_REQUIRED: "+domain);
            values.load(input); return values;
        } catch (java.io.IOException failure) { throw new IllegalStateException("DOMAIN_SERVICE_CATALOG_FAILED",failure); }
    }
    /** A detached generated service of a domain, used for its signature and metadata. */
    public static Service prototype(String qualifiedService) {
        return PROTOTYPES.computeIfAbsent(qualifiedService,name -> {
            String domain = name.substring(0,name.indexOf('.'));
            String type = catalog(domain).getProperty(name);
            if (type == null) throw new IllegalStateException("DOMAIN_SERVICE_NOT_DECLARED: "+name);
            try { return (Service)Class.forName(type).getConstructor().newInstance(); }
            catch (ReflectiveOperationException failure) { throw new IllegalStateException("DOMAIN_SERVICE_PROTOTYPE_FAILED",failure); }
        });
    }
    public static void configure(Properties application,String prefix,List<String> domains,Map<String,Properties> physical) {
        PROTOTYPES.clear(); remote = null;
        List<DomainRemoteRouting> routings = DistributedExtensions.load(DomainRemoteRouting.class);
        if (routings.isEmpty()) {
            for (String domain : domains) {
                Properties values = physical.get(domain);
                if (values == null) continue;
                if (!values.getProperty("domainRoutes","").isBlank())
                    throw DistributedExtensions.required("APP domainRoute (multi-process deployment) of domain " + domain);
                if (!values.getProperty("config.domainRpcToken","").isBlank())
                    throw DistributedExtensions.required("PHY domainRpcToken (multi-process deployment) of domain " + domain);
            }
            ready = false;
            return;
        }
        if (routings.size() > 1) throw new IllegalStateException("DOMAIN_REMOTE_ROUTING_AMBIGUOUS");
        DomainRemoteRouting routing = routings.get(0);
        routing.configure(application, prefix, domains, physical);
        remote = routing; ready = false;
    }
    public static boolean isRemote(String service) {
        DomainRemoteRouting routing = remote;
        return routing != null && routing.isRemote(service.substring(0,service.indexOf('.')));
    }
    public static boolean isReady() { return ready; }
    public static void markReady() { ready=true; }
    /** Checks remote peers before this application accepts work; nothing to check in a single process. */
    public static void verifyPeers() {
        DomainRemoteRouting routing = remote;
        if (routing != null) routing.verifyPeers();
    }
    static Object[] invoke(String name,Service prototype,Object[] participants,java.lang.reflect.Type[] types,
                           com.servpp.service.repository.BlankReadKeys.Intent blankKeys) {
        DomainRemoteRouting routing = remote;
        if (routing == null) throw DistributedExtensions.required("Remote domain call " + name);
        return routing.invoke(name, prototype, participants, types, blankKeys);
    }
    /** The generated lexical call site of the running atomic call, or null. */
    public static String currentCallSite() { return CALL_SITE.get(); }
    /** The occurrence number of {@code callKey} within the current scenario scope (request serials of remote calls). */
    public static int nextCall(String callKey) {
        return CALLS.get().computeIfAbsent(callKey,ignored -> new AtomicInteger()).getAndIncrement();
    }
    /** Generated lexical call sites separate parallel occurrences of the same atomic service. */
    public static void atCallSite(String site, Runnable action) {
        String previous=CALL_SITE.get();
        CALL_SITE.set(previous==null?site:previous+"/"+site);
        try { action.run(); } finally { restoreCallSite(previous); }
    }
    private static void restoreCallSite(String site) {
        if (site==null) CALL_SITE.remove(); else CALL_SITE.set(site);
    }
    static void executeScope(Runnable action) {
        var previous=CALLS.get(); String previousSite=CALL_SITE.get();
        CALLS.set(new ConcurrentHashMap<>()); CALL_SITE.remove();
        try { action.run(); } finally { CALLS.set(previous); restoreCallSite(previousSite); }
    }
    static Runnable bindScope(Runnable action) {
        var shared=CALLS.get(); String sharedSite=CALL_SITE.get();
        return () -> {
            var previous=CALLS.get(); String previousSite=CALL_SITE.get();
            CALLS.set(shared); restoreCallSite(sharedSite);
            try { action.run(); } finally { CALLS.set(previous); restoreCallSite(previousSite); }
        };
    }
}
