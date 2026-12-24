package com.servpp.service.server;

import com.servpp.ILogable;
import com.servpp.service.Service;
import org.slf4j.Logger;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * @author lidong@date 2023-11-16@version 1.0
 */
public class DefaultServiceContainer implements IServiceContainer {
    private static volatile DefaultServiceContainer instance;
    private static ILogable logable = new ILogable() {
        @Override
        public Logger getLogger() {
            return ILogable.super.getLogger();
        }
    };

    /** The process container; it holds what the generated application registers and never discovers services itself. */
    public static DefaultServiceContainer getInstance(){
        synchronized (DefaultServiceContainer.class) {
            if (instance == null) instance = new DefaultServiceContainer();
        }
        return instance;
    }

    DefaultServiceContainer(){
    }
    private Map<String,Service> serviceMap = new ConcurrentHashMap<>();
    /** Decided at registration: a registered service runs APP after-schedules or belongs to a hosted push group. */
    volatile boolean scheduling;

    /**
     * Whether the process container holds a service whose runs publish into a ScheduledServices Scope (A-1224); the
     * front-end entry opens a Scope only then, so an application without schedules or push groups pays nothing.
     */
    public static boolean hasSchedulingServices() {
        DefaultServiceContainer container = instance;
        return container != null && container.scheduling;
    }

    private void noteScheduling(Service service) {
        if (service instanceof com.servpp.service.runtime.ScheduledServices
                || service instanceof com.servpp.service.transaction.HostedPushBinding.GeneratedService)
            scheduling = true;
    }

    public void loadFromList(List<Service> services){
        for(Service service:services){
            noteScheduling(service);
            serviceMap.put(service.getName(),service);
        }
    }

    /**
     * Test helper only (no runtime caller): builds a generated service through its constructor, passing the callees
     * already registered in {@code services}. Generated code constructs services in {@code <App>Application}; this
     * stays for compiler tests and spp-distributed's OpexV011HostedPushTest until they boot the application.
     */
    public static Service construct(Class<?> type, DefaultServiceContainer services) throws ReflectiveOperationException {
        var constructors = type.getConstructors();
        if (constructors.length != 1) throw new IllegalStateException("Generated service " + type.getName() + " must have one public constructor");
        var constructor = constructors[0];
        Object[] callees = new Object[constructor.getParameterCount()];
        for (int i = 0; i < callees.length; i++) {
            String name = calleeName(constructor.getParameterTypes()[i]);
            int dot = name.indexOf('.');
            callees[i] = dot < 0 ? services.getService(name) : services.getService(name.substring(0, dot), name.substring(dot + 1));
        }
        return (Service) constructor.newInstance(callees);
    }

    /** {@code <domain>.<service>} of a generated handler type {@code ...<domain>.handler.<Service>}. */
    public static String calleeName(Class<?> handler) {
        String pkg = handler.getPackageName(), simple = handler.getSimpleName();
        String name = Character.toLowerCase(simple.charAt(0)) + simple.substring(1);
        if (!pkg.endsWith(".handler")) return name;
        String domainPackage = pkg.substring(0, pkg.length() - ".handler".length());
        return domainPackage.substring(domainPackage.lastIndexOf('.') + 1) + "." + name;
    }


    @Override
    public Service getService(String name) {
        return serviceMap.get(name);
    }

    /** Explicit domain identity; the fallback keeps legacy single-domain artifacts working. */
    public Service getService(String domain, String name) {
        Service qualified = serviceMap.get(domain + "." + name);
        return qualified != null ? qualified : serviceMap.get(name);
    }

    public Service registerService(String name, Service service){
        noteScheduling(service);
        return serviceMap.put(name,service);
    }

    public void clear() {
        serviceMap.clear();
        scheduling = false;
    }

}
