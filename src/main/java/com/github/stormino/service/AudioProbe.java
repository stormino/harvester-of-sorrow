package com.github.stormino.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/** The audio languages of a video file on disk, read with ffprobe. */
@Slf4j
@Component
public class AudioProbe {

    /** The language tags of the audio streams ("eng", "ita"; "und" when untagged), empty when ffprobe fails. */
    public Optional<List<String>> languages(Path file) {
        ProcessBuilder pb = new ProcessBuilder("ffprobe", "-v", "error", "-select_streams", "a",
                "-show_entries", "stream_tags=language", "-of", "csv=p=0", file.toString())
                .redirectErrorStream(true);
        try {
            Process p = pb.start();
            byte[] out = p.getInputStream().readAllBytes();
            if (!p.waitFor(60, TimeUnit.SECONDS) || p.exitValue() != 0) {
                p.destroyForcibly();
                log.debug("ffprobe failed on {}: {}", file, new String(out, StandardCharsets.UTF_8).strip());
                return Optional.empty();
            }
            return Optional.of(Arrays.stream(new String(out, StandardCharsets.UTF_8).split("\\R"))
                    .map(String::strip).map(l -> l.isEmpty() ? "und" : l).toList());
        } catch (IOException e) {
            log.debug("ffprobe not available: {}", e.getMessage());
            return Optional.empty();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        }
    }
}
