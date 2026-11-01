package de.erethon.mccinema.commands;

import de.erethon.mccinema.MCCinema;
import de.erethon.mccinema.download.YoutubeDownloadManager.MediaDetails;
import de.erethon.mccinema.screen.Screen;
import de.erethon.mccinema.video.DcpComposition;
import de.erethon.mccinema.video.VideoFileTypes;
import de.erethon.mccinema.video.VideoPlayer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public class ListCommand {
    private final MCCinema plugin = MCCinema.getInstance();
    private final File videosDir = new File(plugin.getDataFolder(), "videos");
    private final VideoListCache cache = new VideoListCache(videosDir);

    public void listScreens(CommandSender sender) {
        List<Screen> screens = new ArrayList<>(plugin.getScreenManager().getAllScreens());
        screens.sort(Comparator.comparing(Screen::getName, String.CASE_INSENSITIVE_ORDER));
        if (screens.isEmpty()) {
            sender.sendMessage(Component.text("No screens created yet. Use /mcc create <name>.",
                NamedTextColor.GRAY));
            return;
        }
        sender.sendMessage(header("Screens", screens.size()));
        for (Screen screen : screens) {
            VideoPlayer player = plugin.getVideoPlayer(screen);
            TextComponent.Builder line = Component.text()
                .append(Component.text("  " + statusIcon(player) + " ", statusColor(player)))
                .append(Component.text(screen.getName(), NamedTextColor.WHITE))
                .append(Component.text("  " + screen.getMapWidth() + "×" + screen.getMapHeight()
                    + " maps", NamedTextColor.GRAY));
            if (player != null && player.getVideoFile() != null) {
                line.append(Component.text("  •  " + player.getVideoFile().getName(),
                    NamedTextColor.DARK_GRAY));
            } else if (player != null && player.isLiveStream()) {
                line.append(Component.text("  •  LIVE", NamedTextColor.RED));
            }
            sender.sendMessage(line.build().hoverEvent(HoverEvent.showText(screenHover(screen, player))));
        }
    }

    public void listVideos(CommandSender sender) {
        if (!videosDir.isDirectory() && !videosDir.mkdirs()) {
            sender.sendMessage(Component.text("Could not open the videos directory.", NamedTextColor.RED));
            return;
        }
        File[] files = videosDir.listFiles(VideoFileTypes::isPlayable);
        if (files == null || files.length == 0) {
            sender.sendMessage(Component.text("No video files found in " + videosDir.getAbsolutePath(),
                NamedTextColor.GRAY));
            return;
        }
        Arrays.sort(files, Comparator.comparing(File::getName, String.CASE_INSENSITIVE_ORDER));
        sender.sendMessage(Component.text("Reading video details…", NamedTextColor.GRAY));
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            List<Component> lines = new ArrayList<>(files.length);
            Set<String> names = new LinkedHashSet<>();
            for (File file : files) {
                names.add(file.getName());
                lines.add(videoLine(file));
            }
            cache.retain(names);
            try {
                cache.save();
            } catch (Exception error) {
                plugin.getLogger().warning("Could not save video list metadata cache: " + error.getMessage());
            }
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (sender instanceof Player player && !player.isOnline()) return;
                sender.sendMessage(header("Videos", lines.size()));
                // A separate message per file keeps every hover below the chat packet limit.
                for (Component line : lines) sender.sendMessage(line);
            });
        });
    }

    private Component videoLine(File file) {
        MediaDetails details = cache.get(file);
        if (details == null) {
            try {
                File probeInput = file;
                if (DcpComposition.isDcp(file)) {
                    DcpComposition dcp = DcpComposition.resolve(file,
                        new File(plugin.getDataFolder(), "dcp-cache"));
                    probeInput = dcp.picture();
                    details = plugin.getYoutubeDownloadManager().probeMedia(probeInput);
                    if (details != null) {
                        MediaDetails sound = dcp.sound() == null ? null
                            : plugin.getYoutubeDownloadManager().probeMedia(dcp.sound());
                        details = withDcpDetails(details, sound, dcp.subtitles().names());
                    }
                } else {
                    details = plugin.getYoutubeDownloadManager().probeMedia(probeInput);
                }
                if (details != null) cache.put(file, details);
            } catch (Exception error) {
                plugin.getLogger().warning("Could not inspect " + file.getName() + ": "
                    + error.getMessage());
            }
        }
        String size = file.isDirectory() ? "DCP" : formatFileSize(file.length());
        Component line = Component.text("  ", NamedTextColor.GRAY)
            .append(Component.text(file.getName(), NamedTextColor.WHITE))
            .append(Component.text("  " + size, NamedTextColor.DARK_GRAY));
        return line.hoverEvent(HoverEvent.showText(videoHover(file, details)));
    }

    private static MediaDetails withDcpDetails(MediaDetails picture, MediaDetails sound,
                                                List<String> subtitles) {
        LinkedHashSet<String> names = new LinkedHashSet<>(picture.embeddedSubtitles());
        names.addAll(subtitles);
        return new MediaDetails(picture.width(), picture.height(), picture.durationMs(),
            picture.frameRate(), picture.aspect(), picture.videoCodec(),
            sound == null ? null : sound.audioCodec(), List.copyOf(names),
            picture.bitRate() + (sound == null ? 0 : sound.bitRate()));
    }

    private Component videoHover(File file, MediaDetails details) {
        TextComponent.Builder hover = Component.text().append(Component.text(file.getName(),
            NamedTextColor.GOLD));
        if (details == null) {
            line(hover, "Details", "Unavailable (media probe failed)");
        } else {
            line(hover, "Resolution", details.width() > 0 && details.height() > 0
                ? details.width() + "×" + details.height() : "Unknown");
            line(hover, "Aspect ratio", aspect(details));
            line(hover, "Length", details.durationMs() > 0
                ? VideoPlayer.formatDuration(details.durationMs()) : "Unknown");
            line(hover, "Frame rate", details.frameRate() > 0
                ? String.format(Locale.ROOT, "%.2f fps", details.frameRate()) : "Unknown");
            line(hover, "Video", details.videoCodec() == null ? "Unknown" : details.videoCodec());
            line(hover, "Audio", details.audioCodec() == null ? "None" : details.audioCodec());
            if (details.bitRate() > 0) line(hover, "Bitrate",
                String.format(Locale.ROOT, "%.1f Mb/s", details.bitRate() / 1_000_000.0));
        }
        LinkedHashSet<String> subtitles = new LinkedHashSet<>(
            details == null ? List.of() : details.embeddedSubtitles());
        subtitles.addAll(sidecarLanguages(file));
        line(hover, "Subtitles", subtitles.isEmpty() ? "None" : String.join(", ", subtitles));
        line(hover, "File size", file.isDirectory() ? "DCP directory" : formatFileSize(file.length()));
        return hover.build();
    }

    private static List<String> sidecarLanguages(File file) {
        if (file.isDirectory()) return List.of();
        String name = file.getName();
        int dot = name.lastIndexOf('.');
        String prefix = (dot > 0 ? name.substring(0, dot) : name) + ".";
        File[] sidecars = file.getParentFile().listFiles((directory, candidate) ->
            candidate.toLowerCase(Locale.ROOT).startsWith(prefix.toLowerCase(Locale.ROOT))
                && candidate.toLowerCase(Locale.ROOT).endsWith(".srt"));
        if (sidecars == null) return List.of();
        Arrays.sort(sidecars, Comparator.comparing(File::getName));
        List<String> languages = new ArrayList<>();
        for (File sidecar : sidecars) {
            if (!sidecar.isFile() || sidecar.length() == 0) continue;
            String suffix = sidecar.getName().substring(prefix.length(), sidecar.getName().length() - 4);
            languages.add(suffix.isBlank() ? "default" : suffix.toLowerCase(Locale.ROOT));
        }
        return languages;
    }

    private static Component screenHover(Screen screen, VideoPlayer player) {
        TextComponent.Builder hover = Component.text()
            .append(Component.text(screen.getName(), NamedTextColor.GOLD));
        line(hover, "Status", player == null ? "Idle" : player.getState().name());
        line(hover, "Maps", screen.getMapWidth() + "×" + screen.getMapHeight()
            + " (" + screen.getTotalMaps() + " total)");
        line(hover, "Resolution", screen.getPixelWidth() + "×" + screen.getPixelHeight());
        line(hover, "Aspect ratio", screen.getAspectRatio().getDisplayName());
        line(hover, "Quality", screen.getQualityPreset().toLowerCase(Locale.ROOT));
        line(hover, "Viewers", Integer.toString(screen.getViewers().size()));
        if (screen.getOrigin() != null) {
            var origin = screen.getOrigin();
            String world = origin.getWorld() == null ? "Unknown world" : origin.getWorld().getName();
            line(hover, "Location", world + "  " + origin.getBlockX() + ", "
                + origin.getBlockY() + ", " + origin.getBlockZ());
            if (screen.getFacing() != null) line(hover, "Facing", screen.getFacing().name());
        }
        if (player != null) {
            if (player.getVideoFile() != null) line(hover, "Playing", player.getVideoFile().getName());
            else if (player.isLiveStream()) line(hover, "Stream", player.getSourceName());
            if (player.getTotalDurationMs() > 0) line(hover, "Progress",
                VideoPlayer.formatDuration(player.getCurrentTimeMs()) + " / "
                    + VideoPlayer.formatDuration(player.getTotalDurationMs()));
        }
        return hover.build();
    }

    private static void line(TextComponent.Builder hover, String label, String value) {
        hover.append(Component.text("\n" + label + ": ", NamedTextColor.GRAY));
        hover.append(Component.text(value, NamedTextColor.WHITE));
    }

    private static Component header(String title, int count) {
        return Component.text(title + " (" + count + ")", NamedTextColor.GOLD);
    }

    private static String aspect(MediaDetails details) {
        String value = details.aspect();
        if (value != null && !value.isBlank() && !value.equals("0:1") && !value.equals("N/A")) {
            return value;
        }
        return details.width() > 0 && details.height() > 0
            ? String.format(Locale.ROOT, "%.2f:1", (double) details.width() / details.height())
            : "Unknown";
    }

    private static String statusIcon(VideoPlayer player) {
        if (player == null) return "○";
        return switch (player.getState()) {
            case PLAYING -> "▶";
            case PAUSED -> "⏸";
            case LOADING -> "⟳";
            default -> "○";
        };
    }

    private static NamedTextColor statusColor(VideoPlayer player) {
        if (player == null) return NamedTextColor.DARK_GRAY;
        return switch (player.getState()) {
            case PLAYING -> NamedTextColor.GREEN;
            case PAUSED -> NamedTextColor.YELLOW;
            case LOADING -> NamedTextColor.AQUA;
            default -> NamedTextColor.DARK_GRAY;
        };
    }

    private static String formatFileSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.ROOT, "%.1f KiB", bytes / 1024.0);
        if (bytes < 1024L * 1024 * 1024) return String.format(Locale.ROOT,
            "%.1f MiB", bytes / (1024.0 * 1024));
        return String.format(Locale.ROOT, "%.1f GiB", bytes / (1024.0 * 1024 * 1024));
    }
}
