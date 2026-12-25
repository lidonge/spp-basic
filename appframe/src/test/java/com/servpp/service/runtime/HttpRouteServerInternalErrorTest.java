package com.servpp.service.runtime;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpContext;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpPrincipal;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * The 500 answer to an Error closes the exchange even when the answer itself cannot be written (the client went away,
 * the response had already started): the failure of the reply is kept as suppressed and the pool thread never keeps
 * the exchange open. Over HTTP a successful reply closes the exchange on its own, so the failing reply is driven here
 * directly.
 */
public class HttpRouteServerInternalErrorTest {
    /** An exchange that only records whether it was closed. */
    private static final class Recording extends HttpExchange {
        int closed;
        @Override public Headers getRequestHeaders() { return new Headers(); }
        @Override public Headers getResponseHeaders() { return new Headers(); }
        @Override public URI getRequestURI() { return URI.create("/probe"); }
        @Override public String getRequestMethod() { return "POST"; }
        @Override public HttpContext getHttpContext() { return null; }
        @Override public void close() { closed++; }
        @Override public InputStream getRequestBody() { return new ByteArrayInputStream(new byte[0]); }
        @Override public OutputStream getResponseBody() { return new ByteArrayOutputStream(); }
        @Override public void sendResponseHeaders(int status, long length) throws IOException { throw new IOException("headers already sent"); }
        @Override public InetSocketAddress getRemoteAddress() { return null; }
        @Override public int getResponseCode() { return -1; }
        @Override public InetSocketAddress getLocalAddress() { return null; }
        @Override public String getProtocol() { return "HTTP/1.1"; }
        @Override public Object getAttribute(String name) { return null; }
        @Override public void setAttribute(String name, Object value) { }
        @Override public void setStreams(InputStream input, OutputStream output) { }
        @Override public HttpPrincipal getPrincipal() { return null; }
    }

    @Test public void anAnswerThatCannotBeWrittenStillClosesTheExchange() {
        var exchange = new Recording();
        var error = new AssertionError("internal");
        var unwritten = new IOException("client went away");
        HttpRouteServer.internalError(exchange, error, () -> { throw unwritten; });
        assertEquals("the exchange is closed once", 1, exchange.closed);
        assertEquals(1, error.getSuppressed().length);
        assertSame(unwritten, error.getSuppressed()[0]);
    }

    @Test public void anAnswerWhoseHeadersCannotBeSentStillClosesTheExchange() {
        var exchange = new Recording();
        var error = new AssertionError("internal");
        HttpRouteServer.internalError(exchange, error, () -> exchange.sendResponseHeaders(500, 0));
        assertEquals(1, exchange.closed);
        assertTrue(error.getSuppressed()[0] instanceof IOException);
    }

    /** An Error whose message cannot be read: logging it fails, and the exchange is still closed. */
    @Test public void anErrorThatCannotBeLoggedStillClosesTheExchange() {
        var exchange = new Recording();
        var error = new ExceptionInInitializerError(new IllegalStateException() {
            @Override public String getMessage() { throw new AssertionError("message at db.internal"); }
            @Override public String toString() { throw new AssertionError("string at db.internal"); }
        });
        try { HttpRouteServer.internalError(exchange, error, () -> { }); } catch (Throwable loggingFailed) { /* may propagate */ }
        assertEquals("the exchange is closed once", 1, exchange.closed);
    }
}
