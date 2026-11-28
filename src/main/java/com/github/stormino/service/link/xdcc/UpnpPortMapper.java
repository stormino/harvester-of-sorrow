package com.github.stormino.service.link.xdcc;

import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Opens and closes port forwards on the home router via UPnP IGD, so a passive DCC port is
 * reachable from the internet only while a bot is about to connect.
 */
@Slf4j
final class UpnpPortMapper {

    private static final String[] SERVICES = {
            "urn:schemas-upnp-org:service:WANIPConnection:1",
            "urn:schemas-upnp-org:service:WANIPConnection:2",
            "urn:schemas-upnp-org:service:WANPPPConnection:1"};
    private static final Pattern SERVICE = Pattern.compile(
            "<service>.*?<serviceType>\\s*([^<\\s]+)\\s*</serviceType>.*?<controlURL>\\s*([^<\\s]+)\\s*</controlURL>.*?</service>",
            Pattern.DOTALL);
    private static final Pattern LOCATION = Pattern.compile("(?im)^location:\\s*(\\S+)");
    /** Lease for a forward; it is removed as soon as the bot connects, this only bounds a leak. */
    static final int LEASE_SECONDS = 600;

    private final String descriptionUrl;
    private final String lanIp;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private volatile Control control;

    record Control(URI url, String service) {
    }

    /**
     * @param descriptionUrl the router's UPnP description (e.g. http://192.168.0.1:52869/gatedesc.xml);
     *                       empty: found by SSDP multicast, which does not cross a Docker bridge
     * @param lanIp          LAN address of the machine running HoS, where the router forwards to
     */
    UpnpPortMapper(String descriptionUrl, String lanIp) {
        this.descriptionUrl = descriptionUrl == null ? "" : descriptionUrl.strip();
        this.lanIp = lanIp == null ? "" : lanIp.strip();
    }

    boolean enabled() {
        return !lanIp.isEmpty();
    }

    /** Forwards TCP {@code port} to this machine; false (logged) when the router refuses. */
    boolean open(int port) {
        try {
            Control c = control();
            String args = "<NewRemoteHost></NewRemoteHost><NewExternalPort>" + port + "</NewExternalPort>"
                    + "<NewProtocol>TCP</NewProtocol><NewInternalPort>" + port + "</NewInternalPort>"
                    + "<NewInternalClient>" + lanIp + "</NewInternalClient><NewEnabled>1</NewEnabled>"
                    + "<NewPortMappingDescription>HoS passive DCC</NewPortMappingDescription>"
                    + "<NewLeaseDuration>%d</NewLeaseDuration>";
            Soap r = call(c, "AddPortMapping", args.formatted(LEASE_SECONDS));
            if (r.status != 200 && r.body.contains("725")) { // OnlyPermanentLeasesSupported
                r = call(c, "AddPortMapping", args.formatted(0));
            }
            if (r.status != 200) {
                log.warn("UPnP: router refused to forward port {} (HTTP {}): {}", port, r.status, fault(r.body));
                return false;
            }
            log.info("UPnP: forwarding TCP {} to {}", port, lanIp);
            return true;
        } catch (IOException e) {
            log.warn("UPnP: cannot forward port {}: {}", port, e.getMessage());
            control = null;
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** Removes the forward again (best effort). */
    void close(int port) {
        try {
            Soap r = call(control(), "DeletePortMapping", "<NewRemoteHost></NewRemoteHost><NewExternalPort>" + port
                    + "</NewExternalPort><NewProtocol>TCP</NewProtocol>");
            if (r.status == 200) {
                log.info("UPnP: closed TCP {}", port);
            } else {
                log.warn("UPnP: could not close port {} (HTTP {}): {}", port, r.status, fault(r.body));
            }
        } catch (IOException e) {
            log.warn("UPnP: could not close port {}: {}", port, e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** The router's public IPv4, when it tells. */
    Optional<String> externalIp() {
        try {
            Soap r = call(control(), "GetExternalIPAddress", "");
            Matcher m = Pattern.compile("<NewExternalIPAddress>\\s*([\\d.]+)\\s*<").matcher(r.body);
            return r.status == 200 && m.find() ? Optional.of(m.group(1)) : Optional.empty();
        } catch (IOException e) {
            return Optional.empty();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        }
    }

    private Control control() throws IOException, InterruptedException {
        Control c = control;
        if (c != null) {
            return c;
        }
        URI desc = URI.create(descriptionUrl.isEmpty() ? discover() : descriptionUrl);
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(desc).timeout(Duration.ofSeconds(5)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() != 200) {
            throw new IOException("router description " + desc + " answered " + r.statusCode());
        }
        c = parseControl(desc, r.body()).orElseThrow(() -> new IOException("the router offers no port forwarding"));
        control = c;
        return c;
    }

    static Optional<Control> parseControl(URI desc, String xml) {
        for (String wanted : SERVICES) {
            Matcher m = SERVICE.matcher(xml);
            while (m.find()) {
                if (m.group(1).equals(wanted)) {
                    return Optional.of(new Control(desc.resolve(m.group(2)), wanted));
                }
            }
        }
        return Optional.empty();
    }

    /** SSDP M-SEARCH on the LAN; the first gateway's description URL. */
    private static String discover() throws IOException {
        byte[] msg = ("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\n"
                + "ST: urn:schemas-upnp-org:device:InternetGatewayDevice:1\r\n\r\n").getBytes(StandardCharsets.US_ASCII);
        try (DatagramSocket s = new DatagramSocket()) {
            s.setSoTimeout(3000);
            s.send(new DatagramPacket(msg, msg.length, new InetSocketAddress("239.255.255.250", 1900)));
            byte[] buf = new byte[2048];
            DatagramPacket p = new DatagramPacket(buf, buf.length);
            s.receive(p);
            Matcher m = LOCATION.matcher(new String(buf, 0, p.getLength(), StandardCharsets.US_ASCII));
            if (m.find()) {
                return m.group(1);
            }
            throw new IOException("the router's UPnP answer has no location");
        } catch (SocketTimeoutException e) {
            throw new IOException("no UPnP router answered; set XDCC_UPNP_URL");
        }
    }

    private record Soap(int status, String body) {
    }

    private Soap call(Control c, String action, String args) throws IOException, InterruptedException {
        String body = "<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\""
                + " s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:" + action
                + " xmlns:u=\"" + c.service() + "\">" + args + "</u:" + action + "></s:Body></s:Envelope>";
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(c.url()).timeout(Duration.ofSeconds(5))
                .header("Content-Type", "text/xml; charset=\"utf-8\"")
                .header("SOAPAction", "\"" + c.service() + "#" + action + "\"")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
        return new Soap(r.statusCode(), r.body() == null ? "" : r.body());
    }

    private static String fault(String body) {
        Matcher m = Pattern.compile("<errorDescription>([^<]*)<").matcher(body);
        Matcher code = Pattern.compile("<errorCode>([^<]*)<").matcher(body);
        return (code.find() ? code.group(1) + " " : "") + (m.find() ? m.group(1) : "");
    }
}
