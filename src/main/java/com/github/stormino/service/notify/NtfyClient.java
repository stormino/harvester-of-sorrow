package com.github.stormino.service.notify;

import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Publishes a message to an ntfy topic (JSON publishing to the server's root). */
public class NtfyClient {

    public record Message(String topic, String title, String body, List<String> tags, String click, String attach) {
    }

    private final OkHttpClient http;
    private final ObjectMapper json;
    private final HttpUrl server;

    public NtfyClient(OkHttpClient http, ObjectMapper json, HttpUrl server) {
        this.http = http;
        this.json = json;
        this.server = server;
    }

    public void send(Message m) throws IOException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("topic", m.topic());
        body.put("title", m.title());
        body.put("message", m.body() == null || m.body().isBlank() ? m.title() : m.body());
        if (!m.tags().isEmpty()) {
            body.put("tags", m.tags());
        }
        if (m.click() != null) {
            body.put("click", m.click());
        }
        if (m.attach() != null) {
            body.put("attach", m.attach());
        }
        Request req = new Request.Builder().url(server)
                .post(RequestBody.create(json.writeValueAsString(body), MediaType.get("application/json"))).build();
        try (Response r = http.newCall(req).execute()) {
            if (!r.isSuccessful()) {
                String text = r.body() == null ? "" : r.body().string();
                throw new IOException("ntfy answered " + r.code() + (text.isBlank() ? "" : ": " + text.strip()));
            }
        }
    }
}
