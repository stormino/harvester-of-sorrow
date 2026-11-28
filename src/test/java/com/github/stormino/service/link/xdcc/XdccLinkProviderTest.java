package com.github.stormino.service.link.xdcc;

import com.github.stormino.config.AppProperties;
import com.github.stormino.service.link.LinkCancelledException;
import com.github.stormino.service.link.LinkControl;
import com.github.stormino.service.link.LinkException;
import com.github.stormino.service.link.LinkFile;
import com.github.stormino.service.link.LinkProgress;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(60)
class XdccLinkProviderTest {

    @TempDir
    Path dir;
    FakeIrcNetwork net;
    IrcConnections connections;
    XdccLinkProvider provider;
    AppProperties props;
    final List<String> statuses = new CopyOnWriteArrayList<>();
    final LinkProgress progress = new LinkProgress() {
        @Override
        public void update(long done, long total, double bps) {
        }

        @Override
        public void status(String message) {
            if (message != null) {
                statuses.add(message);
            }
        }
    };

    @BeforeEach
    void setUp() throws Exception {
        net = new FakeIrcNetwork();
        net.file = new byte[700_000];
        new Random(3).nextBytes(net.file);
        net.fileName = "Movie.2020.mkv";
        props = new AppProperties();
        props.getLink().getXdcc().setBotReplyTimeoutSeconds(10);
        props.getLink().getXdcc().setQueueTimeoutMinutes(1);
        props.getLink().getXdcc().setIrcTls(false);
        connections = new IrcConnections(props, org.mockito.Mockito.mock(IrcIdentityService.class));
        provider = new XdccLinkProvider(connections, props);
    }

    @AfterEach
    void tearDown() throws Exception {
        connections.closeAll();
        net.close();
    }

    private LinkFile pack(int n) {
        XdccLink link = new XdccLink("127.0.0.1", net.port(), "#chan", "Bot", n, "FakeNet", "Movie.2020.mkv", null);
        return provider.resolve(link.toUrl()).files().get(0);
    }

    @Test
    void downloadsAPack() throws Exception {
        Path out = provider.download(pack(42), dir, "Movie (2020).mkv", progress, new LinkControl());
        assertEquals(dir.resolve("Movie (2020).mkv"), out);
        assertArrayEquals(net.file, Files.readAllBytes(out));
        assertFalse(Files.exists(dir.resolve("Movie (2020).mkv.part")));
        assertTrue(net.received.stream().anyMatch(l -> l.equals("PRIVMSG Bot :xdcc send #42")), net.received::toString);
        assertTrue(net.received.stream().anyMatch(l -> l.equals("JOIN #chan")));
        assertTrue(statuses.stream().anyMatch(s -> s.contains("Sending you pack #42")), statuses::toString);
    }

    @Test
    void waitsInTheBotQueueThenDownloads() throws Exception {
        net.onRequest = (n, nick, p) -> {
            n.botNotice("Tutti gli slot sono occupati, sei in coda in posizione 2");
            new Thread(() -> {
                try {
                    Thread.sleep(500);
                    n.offer();
                } catch (Exception ignored) {
                    // test
                }
            }).start();
        };
        Path out = provider.download(pack(1), dir, "a.mkv", progress, new LinkControl());
        assertArrayEquals(net.file, Files.readAllBytes(out));
        assertTrue(statuses.stream().anyMatch(s -> s.contains("posizione 2")), statuses::toString);
    }

    @Test
    void refusalsFailWithTheBotsWords() {
        net.onRequest = (n, nick, p) -> n.botNotice("** Invalid Pack Number, Try Again");
        LinkException e = assertThrows(LinkException.class,
                () -> provider.download(pack(999), dir, "a.mkv", progress, new LinkControl()));
        assertEquals("Bot: ** Invalid Pack Number, Try Again", e.getMessage());
    }

    @Test
    void botMustBeInTheChannel() {
        net.botInChannel = false;
        LinkException e = assertThrows(LinkException.class,
                () -> provider.download(pack(1), dir, "a.mkv", progress, new LinkControl()));
        assertTrue(e.getMessage().contains("is not in #chan"), e.getMessage());
    }

    @Test
    void resumesAPartialFile() throws Exception {
        Files.write(dir.resolve("a.mkv.part"), java.util.Arrays.copyOf(net.file, 300_000));
        net.acceptResumeAt = 300_000;
        Path out = provider.download(pack(5), dir, "a.mkv", progress, new LinkControl());
        assertArrayEquals(net.file, Files.readAllBytes(out));
        assertTrue(net.received.stream().anyMatch(l -> l.contains("DCC RESUME Movie.2020.mkv") && l.endsWith(" 300000\u0001")),
                net.received::toString);
    }

    @Test
    void passiveDccNeedsAPort() {
        net.onRequest = (n, nick, p) -> n.offerPassive();
        LinkException e = assertThrows(LinkException.class,
                () -> provider.download(pack(1), dir, "a.mkv", progress, new LinkControl()));
        assertTrue(e.getMessage().contains("XDCC_PASSIVE_PORTS"), e.getMessage());
    }

    @Test
    void downloadsOverPassiveDcc() throws Exception {
        int port = enablePassive();
        net.onRequest = (n, nick, p) -> n.offerPassive();
        Path out = provider.download(pack(7), dir, "p.mkv", progress, new LinkControl());
        assertArrayEquals(net.file, Files.readAllBytes(out));
        assertEquals(List.of("\u0001DCC SEND Movie.2020.mkv 2130706433 " + port + " " + net.file.length + " 77\u0001"),
                net.passiveReplies);
    }

    @Test
    void passiveDccResumes() throws Exception {
        enablePassive();
        Files.write(dir.resolve("a.mkv.part"), java.util.Arrays.copyOf(net.file, 300_000));
        net.acceptResumeAt = 300_000;
        net.onRequest = (n, nick, p) -> n.offerPassive();
        Path out = provider.download(pack(5), dir, "a.mkv", progress, new LinkControl());
        assertArrayEquals(net.file, Files.readAllBytes(out));
        assertTrue(net.received.stream().anyMatch(l -> l.contains("DCC RESUME Movie.2020.mkv 0 300000 77")),
                net.received::toString);
    }

    @Test
    void passiveDccBotThatNeverConnects() throws Exception {
        props.getLink().getXdcc().setBotReplyTimeoutSeconds(10);
        enablePassive();
        net.connectBack = false;
        net.onRequest = (n, nick, p) -> n.offerPassive();
        LinkException e = assertThrows(LinkException.class,
                () -> provider.download(pack(1), dir, "a.mkv", progress, new LinkControl()));
        assertTrue(e.getMessage().contains("forwarded"), e.getMessage());
    }

    @Test
    void passiveDccOpensTheRouterPortOnlyWhileWaiting() throws Exception {
        try (UpnpPortMapperTest.FakeRouter router = new UpnpPortMapperTest.FakeRouter()) {
            props.getLink().getXdcc().setUpnpUrl(router.url());
            props.getLink().getXdcc().setUpnpLanIp("192.168.0.7");
            enablePassive();
            props.getLink().getXdcc().setPassiveHost("");
            props.getLink().getXdcc().setPublicIpUrl("http://127.0.0.1:1/");
            provider = new XdccLinkProvider(connections, props);
            net.connectBack = false; // the fake bot would dial 203.0.113.9; just check the handshake
            net.onRequest = (n, nick, p) -> n.offerPassive();
            props.getLink().getXdcc().setBotReplyTimeoutSeconds(10);
            assertThrows(LinkException.class, () -> provider.download(pack(1), dir, "a.mkv", progress, new LinkControl()));
            assertEquals(List.of("AddPortMapping", "GetExternalIPAddress", "DeletePortMapping"), router.calls);
            assertTrue(net.passiveReplies.get(0).contains(" 3405803785 "), net.passiveReplies::toString); // 203.0.113.9
        }
    }

    @Test
    void passivePortsParse() {
        assertEquals(List.of(42010, 42011, 42012, 5000), PassiveDcc.parsePorts(" 42010-42012, 5000"));
        assertEquals(List.of(), PassiveDcc.parsePorts(""));
        assertThrows(IllegalArgumentException.class, () -> PassiveDcc.parsePorts("9-3"));
    }

    /** Turns passive DCC on with a free local port; returns it. */
    private int enablePassive() throws Exception {
        int port;
        try (java.net.ServerSocket ss = new java.net.ServerSocket(0)) {
            port = ss.getLocalPort();
        }
        props.getLink().getXdcc().setPassivePorts(String.valueOf(port));
        props.getLink().getXdcc().setPassiveHost("127.0.0.1");
        provider = new XdccLinkProvider(connections, props);
        return port;
    }

    @Test
    void cancellingWhileQueuedLeavesTheQueue() throws Exception {
        net.onRequest = (n, nick, p) -> n.botNotice("You are in queue position 4");
        LinkControl control = new LinkControl();
        new Thread(() -> {
            try {
                Thread.sleep(800);
            } catch (InterruptedException ignored) {
                // test
            }
            control.cancel();
        }).start();
        assertThrows(LinkCancelledException.class, () -> provider.download(pack(9), dir, "a.mkv", progress, control));
        Thread.sleep(300);
        assertTrue(net.received.stream().anyMatch(l -> l.equals("PRIVMSG Bot :xdcc remove #9")), net.received::toString);
    }

    @Test
    void silentBotsTimeOut() {
        net.onRequest = (n, nick, p) -> { };
        props = new AppProperties();
        props.getLink().getXdcc().setBotReplyTimeoutSeconds(2);
        XdccLinkProvider impatient = new XdccLinkProvider(connections, props);
        LinkException e = assertThrows(LinkException.class,
                () -> impatient.download(pack(1), dir, "a.mkv", progress, new LinkControl()));
        assertEquals("Bot Bot did not answer", e.getMessage());
    }

    @Test
    void fallsBackToTheNextBot() throws Exception {
        XdccLink ghost = new XdccLink("127.0.0.1", net.port(), "#chan", "Ghost", 1, "FakeNet", "Movie.2020.mkv", null);
        XdccLink real = new XdccLink("127.0.0.1", net.port(), "#chan", "Bot", 7, "FakeNet", "Movie.2020.mkv", null);
        String url = ghost.withMirrors(List.of(real)).toUrl();
        assertEquals(1, XdccLink.parse(url).orElseThrow().mirrors().size());
        LinkFile file = provider.resolve(url).files().get(0);
        Path out = provider.download(file, dir, "a.mkv", progress, new LinkControl());
        assertArrayEquals(net.file, Files.readAllBytes(out));
        assertTrue(statuses.stream().anyMatch(s -> s.contains("Trying another bot (2 of 2): Bot")), statuses::toString);
    }

    @Test
    void reportsWhenEveryBotFailed() {
        net.onRequest = (n, nick, p) -> n.botNotice("** Invalid Pack Number");
        XdccLink a = new XdccLink("127.0.0.1", net.port(), "#chan", "Ghost", 1, "FakeNet", "M.mkv", null);
        XdccLink b = new XdccLink("127.0.0.1", net.port(), "#chan", "Bot", 2, "FakeNet", "M.mkv", null);
        LinkFile file = provider.resolve(a.withMirrors(List.of(b)).toUrl()).files().get(0);
        LinkException e = assertThrows(LinkException.class,
                () -> provider.download(file, dir, "a.mkv", progress, new LinkControl()));
        assertEquals("Bot: ** Invalid Pack Number (all 2 bots tried)", e.getMessage());
    }

    @Test
    void refusesAPackThatNowHoldsAnotherFile() {
        net.fileName = "Other.Show.S01E02.mkv";
        LinkException e = assertThrows(PackMovedException.class,
                () -> provider.download(pack(2179), dir, "a.mkv", progress, new LinkControl()));
        assertTrue(e.getMessage().contains("is now Other.Show.S01E02.mkv, not Movie.2020.mkv"), e.getMessage());
        assertTrue(net.received.stream().anyMatch(l -> l.equals("PRIVMSG Bot :xdcc cancel")), net.received::toString);
        assertFalse(Files.exists(dir.resolve("a.mkv")));
    }

    @Test
    void refusesAnOfferForAnotherFileEvenWithoutTheNotice() {
        net.fileName = "Other.mkv";
        net.onRequest = (n, nick, p) -> n.offer();
        assertThrows(PackMovedException.class,
                () -> provider.download(pack(3), dir, "a.mkv", progress, new LinkControl()));
    }

    @Test
    void followsAPackTheBotRenumbered() throws Exception {
        net.onRequest = (n, nick, p) -> {
            if (p == 2179) {
                n.botNotice("** Sending you pack #2179 (\"Other.Show.S01E02.mkv\"), which is 1.2GB.");
            } else {
                FakeIrcNetwork.sendFile(n, nick, p);
            }
        };
        provider = new XdccLinkProvider(connections, props,
                l -> java.util.Optional.of(new XdccLink(l.server(), l.port(), l.channel(), l.bot(), 2127,
                        l.network(), l.fileName(), null)));
        Path out = provider.download(pack(2179), dir, "a.mkv", progress, new LinkControl());
        assertArrayEquals(net.file, Files.readAllBytes(out));
        assertTrue(net.received.stream().anyMatch(l -> l.equals("PRIVMSG Bot :xdcc send #2127")), net.received::toString);
        assertTrue(statuses.stream().anyMatch(s -> s.contains("asking for #2127")), statuses::toString);
    }

    @Test
    void fileNamesMatchLoosely() {
        assertTrue(XdccTransfer.sameFile("Slow.Horses.S06E04.mkv", "slow horses_s06e04.MKV"));
        assertFalse(XdccTransfer.sameFile("Slow.Horses.S06E04.mkv", "Private.Eyes.S01E02.mkv"));
    }

    @Test
    void relocateFindsTheSameFileOnTheSameBot() {
        XdccLink old = new XdccLink("irc.x", 6667, "#THE.SOURCE", "TS-HDTV|HK", 2179, "X", "Slow.Horses.S06E04.mkv", null);
        XdccLink otherBot = new XdccLink("irc.x", 6667, "#THE.SOURCE", "TS-HDTV|GB", 30, "X", "Slow.Horses.S06E04.mkv", null);
        XdccLink otherFile = new XdccLink("irc.x", 6667, "#the.source", "ts-hdtv|hk", 2126, "X", "Slow.Horses.S06E04.x265.mkv", null);
        XdccLink same = new XdccLink("irc.x", 6667, "#the.source", "ts-hdtv|hk", 2127, "X", "Slow.Horses.S06E04.mkv", null);
        XdccSearch search = org.mockito.Mockito.mock(XdccSearch.class);
        org.mockito.Mockito.when(search.search("Slow.Horses.S06E04")).thenReturn(new XdccSearch.Result(
                java.util.stream.Stream.of(otherBot, otherFile, same)
                        .map(l -> new XdccHit("xdcc.eu", "X", l.channel(), l.bot(), l.pack(), "1G", null, l.fileName(), l))
                        .toList(), List.of()));
        assertEquals(2127, XdccLinkProvider.relocate(search, old).orElseThrow().pack());
        assertTrue(XdccLinkProvider.relocate(null, old).isEmpty());
    }
}
