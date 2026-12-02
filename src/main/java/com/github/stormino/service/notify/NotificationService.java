package com.github.stormino.service.notify;

import com.github.stormino.api.ApiException;
import com.github.stormino.config.AppProperties;
import com.github.stormino.model.DownloadStatus;
import com.github.stormino.model.DownloadTask;
import com.github.stormino.service.DownloadFinishedEvent;
import com.github.stormino.service.DownloadQueueService;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.extern.slf4j.Slf4j;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Push notifications through ntfy. Each user turns them on in Settings and subscribes to their random topic in the
 * ntfy app. Notices wait a minute so several become one message, and wait out the user's quiet hours.
 */
@Slf4j
@Service
public class NotificationService {

    @Schema(name = "NotificationSettings")
    public record Settings(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean enabled,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "The ntfy topic to subscribe to") String topic,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "The ntfy server") String server,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Opens the topic in a browser (or the app)") String subscribeUrl,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<Notice.Kind> events,
            @Schema(description = "Quiet hours start, \"23:00\"") String quietFrom,
            @Schema(description = "Quiet hours end, \"08:00\"") String quietTo) {
    }

    @Schema(name = "NotificationSettingsRequest")
    public record Update(boolean enabled, List<Notice.Kind> events, String quietFrom, String quietTo) {
    }

    /** Notices older than this are dropped when ntfy keeps refusing them. */
    static final Duration GIVE_UP = Duration.ofHours(24);
    static final int MAX_BODY = 3500;

    private final JdbcClient jdbc;
    private final NtfyClient ntfy;
    private final String server;
    private final String publicUrl;
    private final Function<String, Optional<DownloadTask>> tasks;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    @Autowired
    public NotificationService(JdbcClient jdbc, ObjectMapper json, AppProperties properties, @Lazy DownloadQueueService queue) {
        this(jdbc, new NtfyClient(new OkHttpClient.Builder().callTimeout(Duration.ofSeconds(20)).build(), json,
                        HttpUrl.get(properties.getNotifications().getNtfyUrl())),
                properties.getNotifications().getNtfyUrl(), properties.getNotifications().getPublicUrl(), queue::getTask,
                Clock.systemDefaultZone());
    }

    NotificationService(JdbcClient jdbc, NtfyClient ntfy, String server, String publicUrl,
                        Function<String, Optional<DownloadTask>> tasks, Clock clock) {
        this.jdbc = jdbc;
        this.ntfy = ntfy;
        this.server = server.replaceAll("/+$", "");
        this.publicUrl = publicUrl == null ? "" : publicUrl.strip().replaceAll("/+$", "");
        this.tasks = tasks;
        this.clock = clock;
    }

    // ---- settings ----

    public Settings settings(String user) {
        return find(user).orElseGet(() -> {
            jdbc.sql("INSERT INTO notify_settings (user_name, topic, enabled, events) VALUES (:u, :t, 0, :e)")
                    .param("u", user).param("t", newTopic()).param("e", names(EnumSet.allOf(Notice.Kind.class))).update();
            return find(user).orElseThrow();
        });
    }

    public Settings update(String user, Update req) {
        settings(user);
        String from = time(req.quietFrom());
        String to = time(req.quietTo());
        if ((from == null) != (to == null)) {
            throw ApiException.badRequest("Give both ends of the quiet hours, or neither");
        }
        Set<Notice.Kind> events = EnumSet.noneOf(Notice.Kind.class);
        if (req.events() != null) {
            events.addAll(req.events());
        }
        jdbc.sql("UPDATE notify_settings SET enabled = :on, events = :e, quiet_from = :f, quiet_to = :t WHERE user_name = :u")
                .param("on", req.enabled() ? 1 : 0)
                .param("e", names(events))
                .param("f", from).param("t", to).param("u", user).update();
        return settings(user);
    }

    /** A new topic, for when the old one was shared by mistake. */
    public Settings changeTopic(String user) {
        settings(user);
        jdbc.sql("UPDATE notify_settings SET topic = :t WHERE user_name = :u").param("t", newTopic()).param("u", user).update();
        return settings(user);
    }

    /** Sends a test message now, whatever the settings say. */
    public void test(String user) {
        Settings s = settings(user);
        try {
            ntfy.send(new NtfyClient.Message(s.topic(), "HoS notifications work",
                    "This is where HoS tells you about finished downloads, titles you can now download and more.",
                    List.of("tada"), click("/settings"), null));
        } catch (IOException e) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "Could not reach " + server + ": " + e.getMessage());
        }
    }

    private Optional<Settings> find(String user) {
        return jdbc.sql("SELECT enabled, topic, events, quiet_from, quiet_to FROM notify_settings WHERE user_name = :u")
                .param("u", user)
                .query((rs, i) -> new Settings(rs.getInt(1) == 1, rs.getString(2), server, server + "/" + rs.getString(2),
                        kinds(rs.getString(3)), rs.getString(4), rs.getString(5)))
                .optional();
    }

    // ---- notices ----

    @EventListener
    public void onNotice(Notice n) {
        LocalDateTime now = LocalDateTime.now(clock);
        for (String user : recipients(n)) {
            jdbc.sql("""
                            INSERT INTO notify_pending (user_name, kind, title, body, image, link, at)
                            VALUES (:u, :k, :t, :b, :i, :l, :at)""")
                    .param("u", user).param("k", n.kind().name()).param("t", n.title()).param("b", n.body())
                    .param("i", n.image()).param("l", n.link()).param("at", now.toString()).update();
        }
    }

    @EventListener
    public void onDownloadFinished(DownloadFinishedEvent e) {
        if (e.status() == DownloadStatus.CANCELLED) {
            return;
        }
        Optional<DownloadTask> task = tasks.apply(e.taskId());
        if (task.isEmpty()) {
            return;
        }
        DownloadTask t = task.get();
        String name = t.getContentType() == DownloadTask.ContentType.TV && t.getSeason() != null && t.getEpisode() != null
                ? "%s S%02dE%02d".formatted(t.getTitle(), t.getSeason(), t.getEpisode())
                : t.getTitle() + (t.getYear() != null ? " (" + t.getYear() + ")" : "");
        if (e.status() == DownloadStatus.COMPLETED) {
            onNotice(new Notice(null, Notice.Kind.DOWNLOADED, name + " downloaded", t.getEpisodeName(), null, "/downloads"));
        } else {
            onNotice(new Notice(null, Notice.Kind.FAILED, "Download failed: " + name,
                    t.getErrorMessage() != null ? t.getErrorMessage() : "Retry it from Downloads", null, "/downloads"));
        }
    }

    private List<String> recipients(Notice n) {
        return jdbc.sql("SELECT user_name, events FROM notify_settings WHERE enabled = 1" + (n.user() != null ? " AND user_name = :u" : ""))
                .params(n.user() != null ? Map.of("u", n.user()) : Map.of())
                .query((rs, i) -> kinds(rs.getString(2)).contains(n.kind()) ? rs.getString(1) : null)
                .list().stream().filter(java.util.Objects::nonNull).toList();
    }

    /** Every minute: what is waiting goes out, one message per user (outside their quiet hours). */
    @Scheduled(fixedDelayString = "PT1M", initialDelayString = "PT1M")
    public void flush() {
        LocalDateTime now = LocalDateTime.now(clock);
        Map<String, List<Pending>> byUser = new LinkedHashMap<>();
        jdbc.sql("SELECT id, user_name, kind, title, body, image, link, at FROM notify_pending ORDER BY id")
                .query((rs, i) -> new Pending(rs.getLong(1), rs.getString(2), Notice.Kind.valueOf(rs.getString(3)),
                        rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7), LocalDateTime.parse(rs.getString(8))))
                .list().forEach(p -> byUser.computeIfAbsent(p.user(), u -> new ArrayList<>()).add(p));
        byUser.forEach((user, pending) -> {
            Optional<Settings> s = find(user);
            if (s.isEmpty() || !s.get().enabled()) {
                delete(pending);
                return;
            }
            if (quiet(s.get(), now.toLocalTime())) {
                return;
            }
            try {
                ntfy.send(message(s.get().topic(), pending));
                delete(pending);
            } catch (IOException e) {
                log.warn("Notifications for '{}' not sent ({} waiting): {}", user, pending.size(), e.getMessage());
                delete(pending.stream().filter(p -> p.at().plus(GIVE_UP).isBefore(now)).toList());
            }
        });
    }

    record Pending(long id, String user, Notice.Kind kind, String title, String body, String image, String link,
                   LocalDateTime at) {
    }

    NtfyClient.Message message(String topic, List<Pending> pending) {
        if (pending.size() == 1) {
            Pending p = pending.getFirst();
            return new NtfyClient.Message(topic, p.title(), p.body(), List.of(tag(p.kind())), click(p.link()), p.image());
        }
        Set<Notice.Kind> kinds = pending.stream().map(Pending::kind).collect(Collectors.toCollection(() -> EnumSet.noneOf(Notice.Kind.class)));
        String body = pending.stream().map(p -> "• " + p.title() + (p.body() != null && !p.body().isBlank() && p.kind() != Notice.Kind.DOWNLOADED ? ": " + p.body() : ""))
                .collect(Collectors.joining("\n"));
        if (body.length() > MAX_BODY) {
            body = body.substring(0, MAX_BODY) + "…";
        }
        String link = pending.stream().map(Pending::link).distinct().count() == 1 ? pending.getFirst().link() : "/";
        String title = kinds.equals(EnumSet.of(Notice.Kind.DOWNLOADED)) ? pending.size() + " downloads finished"
                : pending.size() + " updates from HoS";
        return new NtfyClient.Message(topic, title, body, kinds.stream().map(NotificationService::tag).toList(), click(link), null);
    }

    static boolean quiet(Settings s, LocalTime now) {
        if (s.quietFrom() == null || s.quietTo() == null) {
            return false;
        }
        LocalTime from = LocalTime.parse(s.quietFrom());
        LocalTime to = LocalTime.parse(s.quietTo());
        return from.isBefore(to) ? !now.isBefore(from) && now.isBefore(to) : !now.isBefore(from) || now.isBefore(to);
    }

    private static String tag(Notice.Kind k) {
        return switch (k) {
            case DOWNLOADED -> "white_check_mark";
            case FAILED -> "warning";
            case AVAILABLE -> "sparkles";
            case DUB -> "it";
            case LISTS -> "bookmark_tabs";
        };
    }

    private String click(String link) {
        return publicUrl.isEmpty() || link == null ? null : publicUrl + (link.startsWith("/") ? link : "/" + link);
    }

    private void delete(List<Pending> done) {
        if (!done.isEmpty()) {
            jdbc.sql("DELETE FROM notify_pending WHERE id IN (:ids)").param("ids", done.stream().map(Pending::id).toList()).update();
        }
    }

    private String newTopic() {
        String abc = "abcdefghijkmnpqrstuvwxyz23456789";
        StringBuilder b = new StringBuilder("hos-");
        for (int i = 0; i < 22; i++) {
            b.append(abc.charAt(random.nextInt(abc.length())));
        }
        return b.toString();
    }

    private static String names(Set<Notice.Kind> kinds) {
        return kinds.stream().map(Enum::name).collect(Collectors.joining(","));
    }

    private static List<Notice.Kind> kinds(String csv) {
        return Arrays.stream(csv == null ? new String[0] : csv.split(",")).map(String::strip).filter(x -> !x.isEmpty())
                .flatMap(x -> {
                    try {
                        return java.util.stream.Stream.of(Notice.Kind.valueOf(x));
                    } catch (IllegalArgumentException e) {
                        return java.util.stream.Stream.empty();
                    }
                }).toList();
    }

    /** "23:00" (or "7:30" → "07:30"); null for blank; 400 for nonsense. */
    private static String time(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        try {
            String t = s.strip();
            return LocalTime.parse(t.length() == 4 ? "0" + t : t).toString();
        } catch (DateTimeParseException e) {
            throw ApiException.badRequest("Not a time: " + s + " (use 23:00)");
        }
    }
}
