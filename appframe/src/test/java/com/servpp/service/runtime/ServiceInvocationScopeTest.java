package com.servpp.service.runtime;

import com.servpp.service.transaction.BusinessTraceContext;
import org.junit.Test;
import static org.junit.Assert.*;

public class ServiceInvocationScopeTest {
    public static class Header extends com.servpp.service.ngr.TestModel {
    public String globalSerialNumber;
    public String messageId;
    public Header() { }
    public Header(String globalSerialNumber, String messageId) { this.globalSerialNumber = globalSerialNumber; this.messageId = messageId; }
    public String globalSerialNumber() { return globalSerialNumber; }
    public String messageId() { return messageId; }
 }
    public static class Request extends com.servpp.service.ngr.TestModel {
    public Header appHeader;
    public Request() { }
    public Request(Header appHeader) { this.appHeader = appHeader; }
    public Header appHeader() { return appHeader; }
 }

    @Test public void localEntriesRetainTraceWithoutTheSystemIdempotencyService() {
        assertEquals("trace", ServiceInvocationScope.execute(new Request(new Header("trace", "message")),
                () -> BusinessTraceContext.currentGlobalSerialNumber().orElseThrow()));
        assertEquals("message", ServiceInvocationScope.execute(new Request(new Header("", "message")),
                () -> BusinessTraceContext.currentGlobalSerialNumber().orElseThrow()));
        assertEquals("parent", BusinessTraceContext.execute("parent", () -> ServiceInvocationScope.execute(
                () -> BusinessTraceContext.currentGlobalSerialNumber().orElseThrow())));
        assertTrue(BusinessTraceContext.currentGlobalSerialNumber().isEmpty());
    }

    @Test public void remoteEntriesGetIndependentTraceAndRestoreInvocationContextOnFailure() {
        InvocationContext.remote(InvocationContext.Origin.SERVICE, "caller", "same-serial", () -> {
            String first = ServiceInvocationScope.execute(() -> {
                assertEquals(InvocationContext.Mode.LOCAL, InvocationContext.current().mode());
                return BusinessTraceContext.currentGlobalSerialNumber().orElseThrow();
            });
            String second = ServiceInvocationScope.execute(() -> BusinessTraceContext.currentGlobalSerialNumber().orElseThrow());
            assertNotEquals(first, second);
            assertThrows(IllegalStateException.class, () -> ServiceInvocationScope.execute(() -> { throw new IllegalStateException("failure"); }));
            assertEquals(InvocationContext.Mode.REMOTE, InvocationContext.current().mode());
            assertTrue(BusinessTraceContext.currentGlobalSerialNumber().isEmpty());
            return null;
        });
        assertEquals(InvocationContext.Mode.LOCAL, InvocationContext.current().mode());
    }
}
