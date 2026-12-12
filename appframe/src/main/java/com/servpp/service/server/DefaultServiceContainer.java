package com.servpp.service.server;

import com.servpp.ILogable;
import com.servpp.service.Service;
import org.slf4j.Logger;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;

/**
 * @author lidong@date 2023-11-16@version 1.0
 */
public class DefaultServiceContainer implements IServiceContainer {
    private static DefaultServiceContainer instance;
    private static ILogable logable = new ILogable() {
        @Override
        public Logger getLogger() {
            return ILogable.super.getLogger();
        }
    };

    public static DefaultServiceContainer getInstance(){
        synchronized (DefaultServiceContainer.class) {
            if (instance == null) {
                DefaultServiceContainer candidate = new DefaultServiceContainer();
                InputStream stream = DefaultServiceContainer.class.getResourceAsStream("/services.properties");
                if (stream == null) {
                    instance = candidate;
                    return instance;
                }
                try (InputStream services = stream) {
                    candidate.loadFromProperties(services);
                } catch (IOException | ReflectiveOperationException e) {
                    throw new IllegalStateException("Failed to load generated services from /services.properties.", e);
                }
                instance = candidate;
            }

        }
        return instance;
    }

    DefaultServiceContainer(){
    }
    private Map<String,Service> serviceMap = new ConcurrentHashMap<>();

    public void loadFromList(List<Service> services){
        for(Service service:services){
            serviceMap.put(service.getName(),service);
        }
    }

    void loadFromProperties(InputStream stream) throws IOException, ReflectiveOperationException {
        Properties properties = new Properties();
        properties.load(stream);
        List<LoadedService> loadedServices = new ArrayList<>();
        for (String key : properties.stringPropertyNames()) {
            String className = properties.getProperty(key);
            loadedServices.add(new LoadedService(key, className, instantiate(className)));
        }
        for (LoadedService loadedService : loadedServices) {
            registerService(loadedService.name(), loadedService.service());
            logable.getLogger().info("Service {} loaded,class is {}.",
                    loadedService.name(), loadedService.className());
        }
    }

    private Service instantiate(String className) throws ReflectiveOperationException {
        try {
            return construct(Class.forName(className), this);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw e;
        }
    }

    /**
     * Transitional (NGR S7): builds a generated service through its constructor, passing the callees already
     * registered in {@code services} (generated scenario services take their callees as constructor parameters; the
     * generated {@code <App>Application} wires them directly). Deleted with this container.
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
        return serviceMap.put(name,service);
    }

    public void clear() {
        serviceMap.clear();
    }

    private record LoadedService(String name, String className, Service service) {
    }
}
