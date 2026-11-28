package com.github.stormino.service.link.xdcc;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UpnpPortMapperTest {

    /** A UPnP router with a WANIPConnection service; records each SOAP call. */
    static final class FakeRouter implements AutoCloseable {
        final HttpServer server;
        final List<String> calls = new CopyOnWriteArrayList<>();
        volatile boolean onlyPermanentLeases;
        volatile boolean refuse;

        FakeRouter() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/gatedesc.xml", x -> reply(x, 200, """
                    <root><device><serviceList>
                    <service><serviceType>urn:schemas-microsoft-com:service:OSInfo:1</serviceType>
                    <controlURL>/upnp/control/OSInfo1</controlURL></service>
                    <service><serviceType>urn:schemas-upnp-org:service:WANIPConnection:1</serviceType>
                    <controlURL>/upnp/control/WANIPConn1</controlURL></service>
                    </serviceList></device></root>"""));
            server.createContext("/upnp/control/WANIPConn1", x -> {
                String action = x.getRequestHeaders().getFirst("SOAPAction");
                String body = new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                String name = action.substring(action.indexOf('#') + 1, action.length() - 1);
                calls.add(name + (body.contains("<NewLeaseDuration>0<") ? "(permanent)" : ""));
                if (name.equals("GetExternalIPAddress")) {
                    reply(x, 200, "<NewExternalIPAddress>203.0.113.9</NewExternalIPAddress>");
                } else if (refuse || name.equals("AddPortMapping") && onlyPermanentLeases
                        && !body.contains("<NewLeaseDuration>0<")) {
                    reply(x, 500, "<errorCode>" + (refuse ? "718" : "725") + "</errorCode><errorDescription>no</errorDescription>");
                } else {
                    reply(x, 200, "<ok/>");
                }
            });
            server.start();
        }

        String url() {
            return "http://127.0.0.1:" + server.getAddress().getPort() + "/gatedesc.xml";
        }

        private static void reply(com.sun.net.httpserver.HttpExchange x, int status, String body) throws IOException {
            byte[] b = body.getBytes(StandardCharsets.UTF_8);
            x.sendResponseHeaders(status, b.length);
            x.getResponseBody().write(b);
            x.close();
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }

    FakeRouter router;

    @BeforeEach
    void setUp() throws IOException {
        router = new FakeRouter();
    }

    @AfterEach
    void tearDown() {
        router.close();
    }

    @Test
    void opensAndClosesAPort() {
        UpnpPortMapper upnp = new UpnpPortMapper(router.url(), "192.168.0.7");
        assertTrue(upnp.open(42010));
        upnp.close(42010);
        assertEquals(List.of("AddPortMapping", "DeletePortMapping"), router.calls);
    }

    @Test
    void retriesWithAPermanentLease() {
        router.onlyPermanentLeases = true;
        assertTrue(new UpnpPortMapper(router.url(), "192.168.0.7").open(42010));
        assertEquals(List.of("AddPortMapping", "AddPortMapping(permanent)"), router.calls);
    }

    @Test
    void refusalIsReported() {
        router.refuse = true;
        assertFalse(new UpnpPortMapper(router.url(), "192.168.0.7").open(42010));
    }

    @Test
    void readsTheExternalIp() {
        assertEquals("203.0.113.9", new UpnpPortMapper(router.url(), "192.168.0.7").externalIp().orElseThrow());
    }

    @Test
    void unreachableRouterIsNotFatal() {
        assertFalse(new UpnpPortMapper("http://127.0.0.1:1/gatedesc.xml", "192.168.0.7").open(42010));
    }

    @Test
    void picksTheConnectionService() {
        var c = UpnpPortMapper.parseControl(URI.create("http://r:5/d.xml"),
                "<service><serviceType>urn:schemas-upnp-org:service:WANPPPConnection:1</serviceType>"
                        + "<controlURL>/ctl/ppp</controlURL></service>").orElseThrow();
        assertEquals("http://r:5/ctl/ppp", c.url().toString());
    }
}
