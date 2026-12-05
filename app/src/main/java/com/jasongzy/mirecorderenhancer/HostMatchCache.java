package com.jasongzy.mirecorderenhancer;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

final class HostMatchCache {
    private HostMatchCache() {}

    static Map<String, String> load(Context app, ApplicationInfo host, ApplicationInfo module) throws IOException {
        List<String> paths = new ArrayList<>();
        paths.add(host.sourceDir);
        if (host.splitSourceDirs != null) paths.addAll(List.of(host.splitSourceDirs));
        StringBuilder identity = new StringBuilder();
        for (String path : paths) appendIdentity(identity, path);
        appendIdentity(identity, module.sourceDir);
        Path file = app.getCodeCacheDir().toPath().resolve("mirecorderenhancer-match.properties");
        Properties cached = new Properties();
        try (var input = Files.newInputStream(file)) {
            cached.load(input);
            if (identity.toString().equals(cached.remove("apkIdentity"))) {
                Map<String, String> result = new HashMap<>();
                cached.forEach((k, v) -> result.put((String) k, (String) v));
                return result;
            }
        } catch (NoSuchFileException ignored) {
            // First launch for this installation.
        } catch (IOException | IllegalArgumentException error) {
            Log.w("MiRecorderEnhancer", "Ignoring unreadable match cache", error);
        }
        Map<String, String> result = HostMatcher.match(paths);
        cached.clear();
        cached.setProperty("apkIdentity", identity.toString());
        cached.putAll(result);
        try {
            // The list and the transcription service can populate this cache from different processes.
            Path temp = Files.createTempFile(file.getParent(), "mirecorderenhancer-match-", ".tmp");
            try {
                try (var output = Files.newOutputStream(temp)) {
                    cached.store(output, null);
                }
                Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (IOException error) {
            Log.w("MiRecorderEnhancer", "Unable to cache recorder matches", error);
        }
        return result;
    }

    private static void appendIdentity(StringBuilder identity, String path) {
        File file = new File(path);
        identity.append(path).append(':').append(file.length()).append(':').append(file.lastModified()).append('\n');
    }
}
