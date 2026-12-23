package com.servpp.petdemo;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.datasource.DelegatingDataSource;

final class SpringFaults implements AutoCloseable {
    private static final ThreadLocal<SpringFaults> ACTIVE = new ThreadLocal<>();
    enum Outcome { UNREPORTED, ROLLED_BACK, UNKNOWN }

    private final String service;
    private final String phase;
    private boolean armed;
    private int hits;
    private final int threshold;
    private static final java.util.concurrent.ConcurrentMap<String, Gate> GATES =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final ThreadLocal<java.util.concurrent.atomic.AtomicInteger> DISPOSITION_FAULT = new ThreadLocal<>();
    private boolean triggered;
    private RuntimeException observed;
    private Outcome outcome = Outcome.UNREPORTED;

    private SpringFaults(String service, String phase, int threshold) {
        this.service = service;
        this.phase = phase;
        this.threshold = threshold;
    }

    static SpringFaults activate(String service, String phase) {
        return activate(service, phase, 1);
    }

    static SpringFaults activate(String service, String phase, int threshold) {
        if (ACTIVE.get() != null) throw new IllegalStateException("A fault is already active");
        var fault = new SpringFaults(service, phase, threshold);
        ACTIVE.set(fault);
        return fault;
    }

    static AutoCloseable dispositionFault(java.util.concurrent.atomic.AtomicInteger attempts) {
        DISPOSITION_FAULT.set(attempts);
        return DISPOSITION_FAULT::remove;
    }

    static Gate barrier(String service, int participants) {
        return gate(service, new java.util.concurrent.CountDownLatch(participants), null);
    }

    static Gate gate(String service, java.util.concurrent.CountDownLatch reached,
                     java.util.concurrent.CountDownLatch resume) {
        var gate = new Gate(service, reached, resume);
        if (GATES.putIfAbsent(service, gate) != null) throw new IllegalStateException("Gate is already active");
        return gate;
    }

    record Gate(String service, java.util.concurrent.CountDownLatch reached,
                java.util.concurrent.CountDownLatch resume) implements AutoCloseable {
        void pass() {
            if (reached.getCount() == 0) return;
            reached.countDown();
            var release = resume == null ? reached : resume;
            try {
                if (!release.await(20, java.util.concurrent.TimeUnit.SECONDS))
                    throw new IllegalStateException("TEST_SERVICE_GATE_TIMEOUT");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(interrupted);
            }
        }

        void verifyReached() {
            if (reached.getCount() != 0) throw new AssertionError("Gate did not reach " + service);
        }

        @Override public void close() {
            GATES.remove(service, this);
        }
    }

    int hits() {
        return hits;
    }

    void verifyTriggered() {
        if (!triggered) throw new AssertionError("Fault did not trigger: " + service + "/" + phase);
    }

    static Outcome outcome(Throwable failure) {
        var fault = ACTIVE.get();
        return fault != null && fault.triggered ? fault.outcome : Outcome.UNREPORTED;
    }

    @Override public void close() {
        ACTIVE.remove();
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Configuration {
        @Bean @org.springframework.context.annotation.Primary
        com.servpp.generated.InvocationTrace parityTrace() {
            return new com.servpp.generated.InvocationTrace() {
                @Override public Observation begin(String service, String kind, java.util.List<Hook> hooks) {
                    var gate = GATES.get(service);
                    if (gate != null) gate.pass();
                    return super.begin(service, kind, hooks);
                }
            };
        }

        @Bean static BeanPostProcessor parityInterceptors() {
            return new BeanPostProcessor() {
                @Override public Object postProcessAfterInitialization(Object bean, String name) {
                    if (bean instanceof DataSource pool) return new DelegatingDataSource(pool) {
                        @Override public Connection getConnection() throws SQLException {
                            return connection(super.getConnection());
                        }
                        @Override public Connection getConnection(String user, String password) throws SQLException {
                            return connection(super.getConnection(user, password));
                        }
                    };
                    for (var type : bean.getClass().getInterfaces()) {
                        if (type.getName().startsWith("com.servpp.generated.") && type.getSimpleName().endsWith("Mapper"))
                            return Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type},
                                    (proxy, method, args) -> mapper(bean, method, args));
                    }
                    return bean;
                }
            };
        }
    }

    private static Object mapper(Object mapper, Method method, Object[] args) throws Throwable {
        var fault = ACTIVE.get();
        String name = method.getDeclaringClass().getSimpleName() + "." + method.getName();
        var disposition = DISPOSITION_FAULT.get();
        // The store inserts through sppInsert (default method keeping the insert image, 9deaef91); a JDK proxy
        // only sees the interface call, so match both entry points.
        if (disposition != null && (name.equals("CashFailureRecordMapper.insert")
                || name.equals("CashFailureRecordMapper.sppInsert"))) {
            disposition.incrementAndGet();
            throw new IllegalStateException("TEST_FAILURE_RECORD_UNAVAILABLE");
        }
        if (fault == null || fault.triggered || !fault.matches(name, args)) return invoke(mapper, method, args);
        if (++fault.hits != fault.threshold) return invoke(mapper, method, args);
        if (fault.phase.equals("before")) throw fault.trigger();
        Object result = invoke(mapper, method, args);
        switch (fault.phase) {
            case "after" -> throw fault.trigger();
            case "commitBefore", "commitAfter" -> fault.armed = true;
            case "beforeCommit", "afterCommit" -> fault.registerCommitFault();
            default -> throw new IllegalArgumentException(fault.phase);
        }
        return result;
    }

    private boolean matches(String mapperMethod, Object[] args) {
        return switch (service) {
            // A read-only find goes through the default method sppRead (row cache / merged quantum rows / insert images).
            case "petshop.findBuyer" -> mapperMethod.equals("BuyerMapper.findById") || mapperMethod.equals("BuyerMapper.sppRead");
            case "petshop.insertShopOrder" -> mapperMethod.equals("ShopOrderMapper.insert");
            case "petshop.payOrderFunds" -> mapperMethod.equals("BuyerMapper.recordTransfer")
                    && args[0].equals("Buyer.wallet") && args[2].equals("Merchant.cash");
            case "petshop.updatePetReservationAgreement" -> mapperMethod.equals("PetReservationAgreementMapper.update");
            case "bankdeposit.insertCashDepositAgreement" -> mapperMethod.equals("CashDepositAgreementMapper.insert");
            case "bankdeposit.insertCashReversalAgreement" -> mapperMethod.equals("CashReversalAgreementMapper.insert");
            case "bankdeposit.insertCashReversalPostingLine" -> mapperMethod.equals("CashReversalPostingLineMapper.insert");
            case "bankdeposit.insertDepositPostingLine" -> mapperMethod.equals("DepositPostingLineMapper.insert");
            default -> false;
        };
    }

    private void registerCommitFault() {
        org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                new org.springframework.transaction.support.TransactionSynchronization() {
                    @Override public void beforeCommit(boolean readOnly) {
                        if (phase.equals("beforeCommit")) throw trigger();
                    }

                    @Override public void afterCommit() {
                        if (phase.equals("afterCommit")) throw trigger();
                    }
                });
    }

    private RuntimeException trigger() {
        triggered = true;
        observed = new IllegalStateException("EXAMPLE_SERVICE_FAULT");
        return observed;
    }

    private static Connection connection(Connection actual) {
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class},
                (proxy, method, args) -> {
                    var fault = ACTIVE.get();
                    if (fault != null && method.getName().equals("commit") && fault.armed && !fault.triggered) {
                        if (fault.phase.equals("commitBefore")) actual.rollback();
                        else actual.commit();
                        fault.triggered = true;
                        fault.outcome = Outcome.UNKNOWN;
                        throw new SQLException("EXAMPLE_JDBC_COMMIT", "08007");
                    }
                    Object result = invoke(actual, method, args);
                    if (fault != null && method.getName().equals("rollback")
                            && fault.observed != null && fault.outcome != Outcome.UNKNOWN)
                        fault.outcome = Outcome.ROLLED_BACK;
                    return result;
                });
    }

    private static Object invoke(Object target, Method method, Object[] arguments) throws Throwable {
        try {
            return method.invoke(target, arguments);
        } catch (InvocationTargetException wrapped) {
            throw wrapped.getCause();
        }
    }
}
