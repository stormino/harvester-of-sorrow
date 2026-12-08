package com.github.stormino.service.upload;

import com.github.stormino.service.link.LinkControl;
import com.github.stormino.service.link.LinkException;
import com.github.stormino.service.link.LinkFile;
import com.github.stormino.service.link.LinkProgress;
import com.github.stormino.service.link.LinkProvider;
import com.github.stormino.service.link.LinkResolution;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Optional;

/**
 * Files that are already here: finished uploads ({@code upload:<id>}) and files in the drop folder
 * ({@code inbox:<relative path>}). They go through the same review and queue as links; "downloading"
 * one moves it into the task's work folder (next to the uploads, so it is a rename), and from there it
 * is moved into the library.
 */
@Slf4j
@Component
public class UploadLinkProvider implements LinkProvider {

    public static final String ID = "upload";
    public static final String UPLOAD_SCHEME = "upload:";
    public static final String INBOX_SCHEME = "inbox:";

    private final UploadStore store;
    private final Inbox inbox;

    public UploadLinkProvider(UploadStore store, Inbox inbox) {
        this.store = store;
        this.inbox = inbox;
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String displayName() {
        return "Upload";
    }

    @Override
    public int matchScore(String url) {
        return url != null && (url.startsWith(UPLOAD_SCHEME) || url.startsWith(INBOX_SCHEME)) ? SCORE_SPECIFIC : SCORE_NONE;
    }

    @Override
    public boolean selectable() {
        return false;
    }

    @Override
    public Optional<Path> workRoot() {
        return Optional.of(store.root().resolve("tasks"));
    }

    @Override
    public LinkResolution resolve(String url) {
        LinkFile file = describe(url);
        return new LinkResolution(ID, url, false, file.fileName(), List.of(file), 0);
    }

    /** The upload or drop-folder file behind {@code url}. */
    LinkFile describe(String url) {
        if (url.startsWith(UPLOAD_SCHEME)) {
            Upload u = store.find(url.substring(UPLOAD_SCHEME.length()))
                    .orElseThrow(() -> new LinkException("Unknown upload: " + url));
            if (!u.complete()) {
                throw new LinkException(u.fileName() + " is still uploading");
            }
            return new LinkFile(url, u.fileName(), u.length(), List.of());
        }
        if (url.startsWith(INBOX_SCHEME)) {
            Inbox.InboxFile f = inbox.find(url.substring(INBOX_SCHEME.length()))
                    .orElseThrow(() -> new LinkException("Not in the drop folder: " + url));
            return new LinkFile(url, f.fileName(), f.size(), f.folders());
        }
        throw new LinkException("Not an upload: " + url);
    }

    /**
     * Moves the file into {@code workDir}. On a retry the file is already there (the upload is gone),
     * and that copy is used.
     */
    @Override
    public Path download(LinkFile file, Path workDir, String targetName, LinkProgress progress, LinkControl control) {
        if (control.isCancelled()) {
            throw new com.github.stormino.service.link.LinkCancelledException("Cancelled");
        }
        Path target = workDir.resolve(targetName);
        Optional<Path> source = source(file.url());
        try {
            if (source.isEmpty() || !Files.isRegularFile(source.get())) {
                if (Files.isRegularFile(target)) {
                    return done(target, progress);
                }
                throw new LinkException(file.fileName() + " is no longer there");
            }
            Files.createDirectories(workDir);
            progress.status("Moving");
            Files.move(source.get(), target, StandardCopyOption.REPLACE_EXISTING);
            if (file.url().startsWith(UPLOAD_SCHEME)) {
                store.delete(file.url().substring(UPLOAD_SCHEME.length()));
            } else {
                inbox.pruneEmptyFolders(source.get());
            }
            log.info("Took {} into {}", file.url(), target);
            return done(target, progress);
        } catch (IOException e) {
            throw new LinkException("Cannot move " + file.fileName() + ": " + e.getMessage(), e);
        }
    }

    private Optional<Path> source(String url) {
        if (url.startsWith(UPLOAD_SCHEME)) {
            String id = url.substring(UPLOAD_SCHEME.length());
            return store.find(id).filter(Upload::complete).map(u -> store.dataPath(id));
        }
        if (url.startsWith(INBOX_SCHEME)) {
            return inbox.resolve(url.substring(INBOX_SCHEME.length()));
        }
        return Optional.empty();
    }

    private static Path done(Path target, LinkProgress progress) throws IOException {
        long size = Files.size(target);
        progress.status(null);
        progress.update(size, size, 0);
        return target;
    }
}
