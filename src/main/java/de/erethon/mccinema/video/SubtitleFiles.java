package de.erethon.mccinema.video;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** Finds text subtitles in videos/subtitles, with legacy adjacent files as a fallback. */
public final class SubtitleFiles {
    private SubtitleFiles() {}

    public static List<File> find(File video) {
        if (video == null || video.getParentFile() == null) return List.of();
        String name = video.getName();
        int dot = name.lastIndexOf('.');
        String prefix = (dot > 0 ? name.substring(0, dot) : name) + ".";
        List<File> matches = new ArrayList<>();
        addFrom(new File(video.getParentFile(), "subtitles"), prefix, matches);
        addFrom(video.getParentFile(), prefix, matches);
        return matches;
    }

    public static String language(File video, File subtitle) {
        String name = video.getName();
        int dot = name.lastIndexOf('.');
        int prefixLength = (dot > 0 ? dot : name.length()) + 1;
        String suffix = subtitle.getName().substring(prefixLength, subtitle.getName().length() - 4);
        return suffix.isBlank() ? "default" : suffix.toLowerCase(Locale.ROOT);
    }

    private static void addFrom(File directory, String prefix, List<File> matches) {
        File[] files = directory.listFiles((parent, name) ->
            name.regionMatches(true, 0, prefix, 0, prefix.length())
                && name.toLowerCase(Locale.ROOT).endsWith(".srt"));
        if (files == null) return;
        Arrays.sort(files, Comparator.comparing(File::getName));
        for (File file : files) {
            if (file.isFile() && file.length() > 0) matches.add(file);
        }
    }
}
