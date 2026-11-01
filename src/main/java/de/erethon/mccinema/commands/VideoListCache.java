package de.erethon.mccinema.commands;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import de.erethon.mccinema.download.YoutubeDownloadManager.MediaDetails;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Persistent ffprobe results, invalidated by media size, modification time, or age. */
final class VideoListCache {
    private static final long MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000;
    private final Path path;
    private final Map<String, Entry> entries = new HashMap<>();
    private boolean loaded;
    private boolean dirty;

    VideoListCache(File videosDirectory) {
        path = videosDirectory.toPath().resolve(".mcc-video-info-cache.json");
    }

    synchronized MediaDetails get(File file) {
        load();
        Entry entry = entries.get(file.getName());
        if (entry == null || entry.size != file.length() || entry.modified != file.lastModified()
            || System.currentTimeMillis() - entry.cachedAt > MAX_AGE_MS) return null;
        return entry.details;
    }

    synchronized void put(File file, MediaDetails details) {
        if (details == null) return;
        load();
        entries.put(file.getName(), new Entry(file.length(), file.lastModified(),
            System.currentTimeMillis(), details));
        dirty = true;
    }

    synchronized void retain(Set<String> names) {
        load();
        if (entries.keySet().removeIf(name -> !names.contains(name))) dirty = true;
    }

    synchronized void save() throws IOException {
        if (!dirty) return;
        JSONArray values = new JSONArray();
        for (var item : entries.entrySet()) {
            Entry entry = item.getValue();
            MediaDetails details = entry.details;
            JSONObject value = new JSONObject(true);
            value.put("name", item.getKey());
            value.put("size", entry.size);
            value.put("modified", entry.modified);
            value.put("cachedAt", entry.cachedAt);
            value.put("width", details.width());
            value.put("height", details.height());
            value.put("durationMs", details.durationMs());
            value.put("frameRate", details.frameRate());
            value.put("aspect", details.aspect());
            value.put("videoCodec", details.videoCodec());
            value.put("audioCodec", details.audioCodec());
            value.put("subtitles", details.embeddedSubtitles());
            value.put("bitRate", details.bitRate());
            values.add(value);
        }
        JSONObject root = new JSONObject(true);
        root.put("version", 1);
        root.put("entries", values);
        Files.createDirectories(path.getParent());
        Path temporary = path.resolveSibling(path.getFileName() + ".tmp");
        Files.writeString(temporary, JSON.toJSONString(root), StandardCharsets.UTF_8);
        try {
            Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException ignored) {
            Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
        }
        dirty = false;
    }

    private void load() {
        if (loaded) return;
        loaded = true;
        if (!Files.isRegularFile(path)) return;
        try {
            JSONObject root = JSON.parseObject(Files.readString(path, StandardCharsets.UTF_8));
            if (root == null || root.getIntValue("version") != 1) return;
            JSONArray values = root.getJSONArray("entries");
            if (values == null) return;
            for (int i = 0; i < values.size(); i++) {
                JSONObject value = values.getJSONObject(i);
                if (value == null || value.getString("name") == null) continue;
                List<String> subtitles = new ArrayList<>();
                JSONArray names = value.getJSONArray("subtitles");
                if (names != null) for (int j = 0; j < names.size(); j++) {
                    String name = names.getString(j);
                    if (name != null && !name.isBlank()) subtitles.add(name);
                }
                MediaDetails details = new MediaDetails(value.getIntValue("width"),
                    value.getIntValue("height"), value.getLongValue("durationMs"),
                    value.getDoubleValue("frameRate"), value.getString("aspect"),
                    value.getString("videoCodec"), value.getString("audioCodec"),
                    List.copyOf(subtitles), value.getLongValue("bitRate"));
                entries.put(value.getString("name"), new Entry(value.getLongValue("size"),
                    value.getLongValue("modified"), value.getLongValue("cachedAt"), details));
            }
        } catch (Exception ignored) {
        }
    }

    private record Entry(long size, long modified, long cachedAt, MediaDetails details) {}
}
