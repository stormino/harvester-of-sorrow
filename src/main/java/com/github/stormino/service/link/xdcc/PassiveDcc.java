package com.github.stormino.service.link.xdcc;

import com.github.stormino.service.link.LinkException;
import lombok.extern.slf4j.Slf4j;

import java.io.Closeable;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Passive (reverse) DCC: the bot cannot accept connections, so HoS listens on one of its
 * configured ports and tells the bot its public address; the bot connects in. The ports must
 * be reachable from the internet (published by Docker and forwarded by the router).
 */
@Slf4j
final class PassiveDcc {

    private static final Duration IP_TTL = Duration.ofMinutes(30);

    private final List<Integer> ports;
    private final String configuredHost;
    private final URI ipService;
    private final UpnpPortMapper upnp;
    private volatile String detectedIp;
    private volatile long detectedAt;

    /**
     * @param ports     "42010" or "42010-42011"; empty disables passive DCC
     * @param host      public IPv4 address to give bots; empty: ask {@code ipService}
     * @param ipService plain-text "what is my IP" service
     * @param upnp      opens each port on the router while it listens; null or disabled: the
     *                  ports are forwarded by hand
     */
    PassiveDcc(String ports, String host, String ipService, UpnpPortMapper upnp) {
        this.ports = parsePorts(ports);
        this.configuredHost = host == null ? "" : host.strip();
        this.ipService = URI.create(ipService);
        this.upnp = upnp != null && upnp.enabled() ? upnp : null;
    }

    boolean enabled() {
        return !ports.isEmpty();
    }

    static List<Integer> parsePorts(String spec) {
        List<Integer> out = new ArrayList<>();
        if (spec == null || spec.isBlank()) {
            return out;
        }
        for (String part : spec.split(",")) {
            String p = part.strip();
            if (p.isEmpty()) {
                continue;
            }
            String[] range = p.split("-", 2);
            int from = Integer.parseInt(range[0].strip());
            int to = range.length > 1 ? Integer.parseInt(range[1].strip()) : from;
            if (from < 1 || to > 65535 || from > to) {
                throw new IllegalArgumentException("Bad passive DCC port range: " + p);
            }
            for (int i = from; i <= to; i++) {
                out.add(i);
            }
        }
        return out;
    }

    /** The public IPv4 address as the unsigned 32-bit number DCC uses. */
    long publicAddress() {
        String ip = !configuredHost.isEmpty() ? configuredHost
                : upnp != null ? upnp.externalIp().orElseGet(this::detectIp) : detectIp();
        try {
            InetAddress a = InetAddress.getByName(ip);
            if (!(a instanceof Inet4Address)) {
                throw new LinkException("Passive DCC needs an IPv4 address, got " + ip);
            }
            byte[] b = a.getAddress();
            return ((b[0] & 255L) << 24) | ((b[1] & 255L) << 16) | ((b[2] & 255L) << 8) | (b[3] & 255L);
        } catch (IOException e) {
            throw new LinkException("Cannot resolve the passive DCC address " + ip, e);
        }
    }

    private String detectIp() {
        String ip = detectedIp;
        if (ip != null && System.nanoTime() - detectedAt < IP_TTL.toNanos()) {
            return ip;
        }
        try (HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()) {
            HttpResponse<String> r = http.send(HttpRequest.newBuilder(ipService).timeout(Duration.ofSeconds(10)).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            String body = r.body() == null ? "" : r.body().strip();
            if (r.statusCode() != 200 || !body.matches("\\d{1,3}(\\.\\d{1,3}){3}")) {
                throw new LinkException("Cannot find the public IP (" + ipService.getHost() + " answered "
                        + r.statusCode() + "); set XDCC_PASSIVE_HOST");
            }
            detectedIp = body;
            detectedAt = System.nanoTime();
            log.info("Passive DCC: public address {}", body);
            return body;
        } catch (IOException e) {
            throw new LinkException("Cannot find the public IP: " + e.getMessage() + "; set XDCC_PASSIVE_HOST", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LinkException("Interrupted");
        }
    }

    /** Listens on the first free configured port. */
    Listener open() {
        IOException last = null;
        for (int port : ports) {
            ServerSocket ss = null;
            try {
                ss = new ServerSocket();
                ss.setReuseAddress(true);
                ss.bind(new InetSocketAddress(port), 1);
                if (upnp != null) {
                    upnp.open(port); // a refusal is logged; a forward made by hand may still work
                }
                return new Listener(ss, upnp);
            } catch (IOException e) {
                last = e;
                closeQuietly(ss);
            }
        }
        throw new LinkException("All passive DCC ports (" + ports.size() + ") are busy"
                + (last != null ? ": " + last.getMessage() : ""));
    }

    private static void closeQuietly(Closeable c) {
        if (c != null) {
            try {
                c.close();
            } catch (IOException ignored) {
                // closing
            }
        }
    }

    /** One listening port, for one incoming transfer. Closing it stops listening. */
    static final class Listener implements Closeable {
        private final ServerSocket socket;
        private final int port;
        private UpnpPortMapper upnp;

        private Listener(ServerSocket socket, UpnpPortMapper upnp) {
            this.socket = socket;
            this.port = socket.getLocalPort();
            this.upnp = upnp;
        }

        int port() {
            return port;
        }

        /** Waits for the bot; null when it does not connect in time. */
        Socket accept(Duration timeout) throws IOException {
            socket.setSoTimeout((int) Math.max(1, timeout.toMillis()));
            try {
                return socket.accept();
            } catch (SocketTimeoutException e) {
                return null;
            }
        }

        /** Stops listening and removes the router forward; safe to call more than once. */
        @Override
        public synchronized void close() {
            closeQuietly(socket);
            if (upnp != null) {
                UpnpPortMapper u = upnp;
                upnp = null;
                u.close(port);
            }
        }
    }
}
