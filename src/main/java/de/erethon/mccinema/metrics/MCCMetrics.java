package de.erethon.mccinema.metrics;

import de.erethon.mccinema.MCCinema;
import de.erethon.mccinema.download.YoutubeDownloadManager;
import de.erethon.mccinema.screen.Screen;
import org.bstats.bukkit.Metrics;
import org.bstats.charts.AdvancedPie;
import org.bstats.charts.SimplePie;
import org.bstats.charts.SingleLineChart;

import java.io.File;
import java.net.URISyntaxException;
import java.security.CodeSource;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * bStats metrics (https://bstats.org/plugin/bukkit/MCCinema/35814).
 * <p>
 * Every chart registered here must also exist on the bStats page with the same chart ID and type.
 * Usage counters (playbacks, downloads, ...) count events since the last submission (every 30 minutes)
 * and are reset when bStats reads them. Server owners can opt out in plugins/bStats/config.yml.
 */
public final class MCCMetrics {

    private static final int SERVICE_ID = 35814;

    private final MCCinema plugin;

    private final AtomicInteger playbacks = new AtomicInteger();
    private final AtomicInteger downloads = new AtomicInteger();
    private final Map<String, AtomicInteger> playbackSources = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> playbackModes = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> playbackAudio = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> playbackVideoResolutions = new ConcurrentHashMap<>();

    public MCCMetrics(MCCinema plugin) {
        this.plugin = plugin;
    }

    public void start() {
        Metrics metrics = new Metrics(plugin, SERVICE_ID);

        // Setup
        metrics.addCustomChart(new SingleLineChart("screens", () -> screens().size()));
        metrics.addCustomChart(new AdvancedPie("screen_resolution", () -> countScreens(
            screen -> resolutionClass(screen.getPixelHeight()))));
        metrics.addCustomChart(new AdvancedPie("screen_aspect_ratio", () -> countScreens(
            screen -> screen.getAspectRatio().getDisplayName())));
        metrics.addCustomChart(new SimplePie("dithering_mode", () ->
            plugin.getConfig().getString("dithering.mode", "FLOYD_STEINBERG_REDUCED")));
        metrics.addCustomChart(new SimplePie("patch_strategy", () ->
            plugin.getConfig().getString("performance.bandwidth.patching.strategy", "MULTI_REGION")));
        metrics.addCustomChart(new SimplePie("resource_pack_mode", () ->
            plugin.getConfig().getBoolean("resourcepack.enabled", true)
                ? plugin.getConfig().getString("resourcepack.mode", "MCPACKS") : "Disabled"));
        metrics.addCustomChart(new SimplePie("ffmpeg_source", () -> {
            YoutubeDownloadManager downloads = plugin.getYoutubeDownloadManager();
            return downloads == null ? null : downloads.ffmpegSource();
        }));
        metrics.addCustomChart(new SimplePie("yt_dlp_setup", this::ytDlpSetup));
        metrics.addCustomChart(new SimplePie("yt_dlp_channel", () -> {
            YoutubeDownloadManager downloads = plugin.getYoutubeDownloadManager();
            if (downloads == null || !downloads.isReady()) return null;
            return plugin.getConfig().getString("youtube.tools.yt-dlp-channel", "stable").toLowerCase(java.util.Locale.ROOT);
        }));
        metrics.addCustomChart(new SimplePie("javascript_runtime", this::javaScriptRuntime));
        metrics.addCustomChart(new SimplePie("jar_type", this::jarType));

        // Usage since the last submission
        metrics.addCustomChart(new SingleLineChart("playbacks", () -> playbacks.getAndSet(0)));
        metrics.addCustomChart(new SingleLineChart("active_playbacks", plugin::getActivePlaybackCount));
        metrics.addCustomChart(new SingleLineChart("downloads", () -> downloads.getAndSet(0)));
        metrics.addCustomChart(new AdvancedPie("playback_source", () -> drain(playbackSources)));
        metrics.addCustomChart(new AdvancedPie("playback_mode", () -> drain(playbackModes)));
        metrics.addCustomChart(new AdvancedPie("playback_audio", () -> drain(playbackAudio)));
        metrics.addCustomChart(new AdvancedPie("playback_video_resolution", () -> drain(playbackVideoResolutions)));
    }

    /** Called when a playback actually starts (not on resume). */
    public void recordPlayback(boolean liveStream, boolean dcp, boolean film, boolean fullscreen, boolean audio,
                               int videoHeight) {
        playbacks.incrementAndGet();
        increment(playbackSources, liveStream ? "Livestream" : dcp ? "DCP" : "Video file");
        String mode = film ? (fullscreen ? "Fullscreen film" : "Film") : (fullscreen ? "Fullscreen maps" : "Maps");
        increment(playbackModes, mode);
        increment(playbackAudio, audio ? "With audio" : "Without audio");
        if (videoHeight > 0) {
            increment(playbackVideoResolutions, resolutionClass(videoHeight));
        }
    }

    public void recordDownload() {
        downloads.incrementAndGet();
    }

    /** Whether yt-dlp (and its JavaScript runtime) has been set up: needs consent and a working install. */
    private String ytDlpSetup() {
        YoutubeDownloadManager downloads = plugin.getYoutubeDownloadManager();
        if (downloads == null || !downloads.hasUserConsent()) return "Not set up";
        if (downloads.isReady()) return "Set up";
        if (downloads.isInitializing()) return "Setting up";
        return downloads.initializationFailure() != null ? "Setup failed" : "Not set up";
    }

    private String javaScriptRuntime() {
        YoutubeDownloadManager downloads = plugin.getYoutubeDownloadManager();
        if (downloads == null || !downloads.isReady()) return null;
        String version = downloads.jsRuntimeVersion();
        if (version == null) return "None";
        if (version.startsWith("Deno")) return "Deno";
        if (version.startsWith("Node")) return "Node.js";
        return "Other";
    }

    /** "Fat" if JavaCV is bundled in the plugin jar, "Slim" if Paper downloaded it at startup. */
    private String jarType() {
        try {
            CodeSource source = org.bytedeco.javacv.FFmpegFrameGrabber.class.getProtectionDomain().getCodeSource();
            File plugin = new File(MCCMetrics.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            if (source == null) return null;
            return new File(source.getLocation().toURI()).equals(plugin) ? "Fat" : "Slim";
        } catch (URISyntaxException | RuntimeException | LinkageError e) {
            return null;
        }
    }

    private Collection<Screen> screens() {
        return plugin.getScreenManager() == null ? java.util.List.of() : plugin.getScreenManager().getAllScreens();
    }

    private Map<String, Integer> countScreens(java.util.function.Function<Screen, String> classifier) {
        Map<String, Integer> counts = new HashMap<>();
        for (Screen screen : screens()) {
            counts.merge(classifier.apply(screen), 1, Integer::sum);
        }
        return counts;
    }

    private static String resolutionClass(int height) {
        if (height <= 480) return "480p or less";
        if (height <= 720) return "720p";
        if (height <= 1080) return "1080p";
        if (height <= 1440) return "1440p";
        if (height <= 2160) return "4K";
        return "Above 4K";
    }

    private static void increment(Map<String, AtomicInteger> counters, String key) {
        counters.computeIfAbsent(key, ignored -> new AtomicInteger()).incrementAndGet();
    }

    private static Map<String, Integer> drain(Map<String, AtomicInteger> counters) {
        Map<String, Integer> snapshot = new HashMap<>();
        counters.forEach((key, value) -> {
            int count = value.getAndSet(0);
            if (count > 0) snapshot.put(key, count);
        });
        return snapshot;
    }
}
