package de.erethon.mccinema.download;

import de.erethon.mccinema.MCCinema;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;

import java.io.*;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class YoutubeDownloadManager {

    private static final Pattern HTTP_URL = Pattern.compile("(?i)^https?://\\S+$");
    private static final Pattern YOUTUBE_ID = Pattern.compile("^[A-Za-z0-9_-]{11}$");

    /**
     * Turns user input into something safe to hand to yt-dlp: an http(s) URL, or a bare
     * YouTube video ID expanded to a watch URL. Anything else (in particular input starting
     * with '-', which yt-dlp would parse as an option) is rejected.
     */
    public static String normalizeSource(String input) {
        String source = input == null ? "" : input.trim();
        if (HTTP_URL.matcher(source).matches()) {
            return source;
        }
        if (YOUTUBE_ID.matcher(source).matches()) {
            return "https://www.youtube.com/watch?v=" + source;
        }
        throw new IllegalArgumentException("Expected an http(s) URL or an 11-character YouTube video ID.");
    }

    private final MCCinema plugin;
    private final File videosDirectory;
    private final Map<UUID, DownloadTask> activeDownloads = new ConcurrentHashMap<>();
    private final MediaToolchain toolchain;
    private final FfmpegProvider ffmpegProvider;
    private volatile boolean ffmpegDetectionComplete;
    private final AtomicBoolean ffmpegProvisioning = new AtomicBoolean();
    private volatile boolean ffmpegDownloadAttempted;
    private volatile boolean ffmpegWarningLogged;
    private long lastAutomaticRepairMillis;

    public YoutubeDownloadManager(MCCinema plugin) {
        this.plugin = plugin;
        this.videosDirectory = new File(plugin.getDataFolder(), "videos");

        if (!videosDirectory.exists()) {
            videosDirectory.mkdirs();
        }

        this.toolchain = new MediaToolchain(plugin);
        this.ffmpegProvider = new FfmpegProvider(plugin, toolchain.managedFfmpeg().toFile());

        if (hasUserConsent()) {
            initializeAsync().exceptionally(error -> {
                plugin.getLogger().warning("Media resolver initialization failed: " + rootMessage(error));
                return null;
            });
        }
    }

    /**
     * Check if user has given consent to download yt-dlp
     */
    public boolean hasUserConsent() {
        if (!plugin.getConfig().getBoolean("youtube.require-consent", true)) {
            return true;
        }
        if (toolchain.executable().toFile().exists()) {
            return true;
        }
        File dataFile = new File(plugin.getDataFolder(), "data.yml");
        if (dataFile.exists()) {
            org.bukkit.configuration.file.YamlConfiguration data =
                org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(dataFile);
            return data.getBoolean("ytdlp-consent-given", false);
        }

        return false;
    }

    /**
     * Save user consent to data file
     */
    public void saveUserConsent(boolean consent) {
        File dataFile = new File(plugin.getDataFolder(), "data.yml");
        org.bukkit.configuration.file.YamlConfiguration data =
            org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(dataFile);

        data.set("ytdlp-consent-given", consent);
        data.set("ytdlp-consent-timestamp", System.currentTimeMillis());

        try {
            data.save(dataFile);
        } catch (Exception e) {
            plugin.getLogger().warning("Failed to save consent data: " + e.getMessage());
        }
    }

    /** Starts initialization if consent has been granted. */
    public boolean ensureInitialized() {
        if (!hasUserConsent()) {
            return false;
        }
        initializeAsync();
        return true;
    }

    public CompletableFuture<Void> initializeAsync() {
        if (!hasUserConsent()) {
            return CompletableFuture.failedFuture(new IllegalStateException("Media tool download consent is required"));
        }
        return toolchain.initializeAsync().whenComplete((ignored, error) -> provisionFfmpegAsync());
    }

    public CompletableFuture<Void> repairAsync() {
        if (!hasUserConsent()) {
            return CompletableFuture.failedFuture(new IllegalStateException("Media tool download consent is required"));
        }
        ffmpegDownloadAttempted = false;
        ffmpegWarningLogged = false;
        return toolchain.repairAsync().whenComplete((ignored, error) -> provisionFfmpegAsync());
    }

    public RepairRequest requestRepairAsync() {
        if (!hasUserConsent()) {
            return new RepairRequest(
                CompletableFuture.failedFuture(new IllegalStateException("Media tool download consent is required")), true
            );
        }
        MediaToolchain.RepairRequest request = toolchain.requestRepairAsync();
        if (request.started()) {
            ffmpegDownloadAttempted = false;
            ffmpegWarningLogged = false;
        }
        return new RepairRequest(
            request.completion().whenComplete((ignored, error) -> provisionFfmpegAsync()), request.started()
        );
    }

    public record RepairRequest(CompletableFuture<Void> completion, boolean started) {
    }

    /**
     * Makes sure a working ffmpeg is available, downloading a static build into the tools directory if neither
     * the configured, bundled nor system ffmpeg works (e.g. in headless containers that lack the X11 libraries
     * the bundled build links against). Runs in the background and downloads at most once per startup or repair.
     */
    private void provisionFfmpegAsync() {
        if (!ffmpegProvisioning.compareAndSet(false, true)) {
            return;
        }
        CompletableFuture.runAsync(() -> {
            try {
                ensureFfmpegDetected();
                if (ffmpegProvider.available() || ffmpegDownloadAttempted || !hasUserConsent()) {
                    return;
                }
                ffmpegDownloadAttempted = true;
                plugin.getLogger().info("No working ffmpeg found; downloading a static ffmpeg build...");
                toolchain.installStaticFfmpeg();
                synchronized (this) {
                    ffmpegProvider.detect();
                    ffmpegDetectionComplete = true;
                }
            } catch (Exception error) {
                plugin.getLogger().warning("Could not download a static ffmpeg build: " + rootMessage(error));
            } finally {
                if (!ffmpegProvider.available() && !ffmpegWarningLogged) {
                    ffmpegWarningLogged = true;
                    plugin.getLogger().warning("No executable ffmpeg installation is available; merging and FPS "
                        + "conversion will use fallbacks. Set youtube.tools.ffmpeg-path in config.yml to use your "
                        + "own ffmpeg build, or run /mcc media retry.");
                }
                ffmpegProvisioning.set(false);
            }
        });
    }

    private synchronized void ensureFfmpegDetected() {
        if (!ffmpegDetectionComplete) {
            ffmpegProvider.detect();
            ffmpegDetectionComplete = true;
        }
    }

    /** Read container metadata without decoding frames or extracting subtitle assets. */
    public MediaDetails probeMedia(File media) throws Exception {
        ensureFfmpegDetected();
        String probe = ffmpegProvider.ffprobeExecutable();
        if (probe == null) return null;
        List<String> command = new ArrayList<>(List.of(probe, "-v", "error"));
        if (media.getName().endsWith(".ffconcat")) command.addAll(List.of("-safe", "0"));
        command.addAll(List.of("-show_entries",
            "format=duration,bit_rate:stream=index,codec_type,codec_name,width,height,avg_frame_rate,display_aspect_ratio:stream_tags=language",
            "-of", "json", media.getAbsolutePath()));
        ExternalProcess.Result listing = ExternalProcess.run(command, Duration.ofSeconds(20),
            ffmpegProvider.environment());
        if (!listing.successful()) return null;
        JSONObject root = JSON.parseObject(listing.output());
        if (root == null) return null;
        JSONObject format = root.getJSONObject("format");
        long durationMs = format == null ? 0 : Math.round(number(format.getString("duration")) * 1000);
        long bitRate = format == null ? 0 : Math.round(number(format.getString("bit_rate")));
        int width = 0, height = 0;
        double frameRate = 0;
        String aspect = null, videoCodec = null, audioCodec = null;
        Set<String> subtitles = new LinkedHashSet<>();
        var streams = root.getJSONArray("streams");
        if (streams != null) for (int i = 0; i < streams.size(); i++) {
            JSONObject stream = streams.getJSONObject(i);
            if (stream == null) continue;
            String type = stream.getString("codec_type");
            if ("video".equals(type) && videoCodec == null) {
                width = stream.getIntValue("width");
                height = stream.getIntValue("height");
                frameRate = rate(stream.getString("avg_frame_rate"));
                aspect = stream.getString("display_aspect_ratio");
                videoCodec = stream.getString("codec_name");
            } else if ("audio".equals(type) && audioCodec == null) {
                audioCodec = stream.getString("codec_name");
            } else if ("subtitle".equals(type)) {
                JSONObject tags = stream.getJSONObject("tags");
                String language = tags == null ? null : tags.getString("language");
                subtitles.add(language == null || language.isBlank() || language.equals("und")
                    ? "track " + stream.getIntValue("index") : language.toLowerCase(Locale.ROOT));
            }
        }
        return new MediaDetails(width, height, durationMs, frameRate, aspect,
            videoCodec, audioCodec, List.copyOf(subtitles), bitRate);
    }

    private static double rate(String value) {
        if (value == null) return 0;
        int slash = value.indexOf('/');
        if (slash < 0) return number(value);
        double denominator = number(value.substring(slash + 1));
        return denominator > 0 ? number(value.substring(0, slash)) / denominator : 0;
    }

    private static double number(String value) {
        try {
            double parsed = Double.parseDouble(value);
            return Double.isFinite(parsed) && parsed > 0 ? parsed : 0;
        } catch (RuntimeException ignored) {
            return 0;
        }
    }

    public record MediaDetails(int width, int height, long durationMs, double frameRate,
                               String aspect, String videoCodec, String audioCodec,
                               List<String> embeddedSubtitles, long bitRate) {}

    /** Read and cache every convertible embedded text subtitle stream in one media scan. */
    public Map<String, File> extractTextSubtitles(File media, File directory, String cacheKey) throws Exception {
        ensureFfmpegDetected();
        if (!ffmpegProvider.available()) return Map.of();
        String probe = ffmpegProvider.ffprobeExecutable();
        if (probe == null) return Map.of();
        ExternalProcess.Result listing = ExternalProcess.run(List.of(probe, "-v", "error",
            "-select_streams", "s", "-show_entries", "stream=index,codec_name:stream_tags=language",
            "-of", "json", media.getAbsolutePath()), Duration.ofSeconds(30),
            ffmpegProvider.environment());
        if (!listing.successful()) return Map.of();
        JSONObject result = JSON.parseObject(listing.output());
        if (result == null || result.getJSONArray("streams") == null) return Map.of();
        Map<String, File> available = new LinkedHashMap<>();
        List<String> command = new ArrayList<>(List.of(ffmpegProvider.executable(), "-nostdin",
            "-hide_banner", "-loglevel", "error", "-i", media.getAbsolutePath()));
        List<File> pending = new ArrayList<>();
        Files.createDirectories(directory.toPath());
        for (int i = 0; i < result.getJSONArray("streams").size(); i++) {
            JSONObject stream = result.getJSONArray("streams").getJSONObject(i);
            String codec = stream.getString("codec_name");
            if (codec == null || !Set.of("subrip", "ass", "ssa", "mov_text", "webvtt",
                "text", "ttml", "sami", "realtext", "subviewer", "subviewer1",
                "microdvd", "mpl2", "jacosub", "pjs", "scc", "stl").contains(codec)) continue;
            int index = stream.getIntValue("index");
            String language = stream.getJSONObject("tags") == null ? null
                : stream.getJSONObject("tags").getString("language");
            String name = language == null || language.isBlank() || language.equals("und")
                ? "track-" + index : language.toLowerCase(Locale.ROOT);
            if (available.containsKey(name)) name += "-" + index;
            File output = new File(directory, cacheKey + "-" + index + ".srt");
            available.put(name, output);
            if (output.isFile() && output.length() > 0 && output.lastModified() >= media.lastModified()) continue;
            command.addAll(List.of("-map", "0:" + index, "-c:s", "srt", "-y", output.getAbsolutePath()));
            pending.add(output);
        }
        if (!pending.isEmpty()) {
            ExternalProcess.Result extraction = ExternalProcess.run(command, Duration.ofMinutes(3),
                ffmpegProvider.environment());
            if (!extraction.successful()) {
                for (File output : pending) Files.deleteIfExists(output.toPath());
                plugin.getLogger().warning("Could not extract embedded text subtitles: " + extraction.output());
                available.entrySet().removeIf(entry -> !entry.getValue().isFile());
            }
        }
        available.entrySet().removeIf(entry -> !entry.getValue().isFile() || entry.getValue().length() == 0);
        return available;
    }

    private ExternalProcess.Result executeYtDlp(List<String> arguments, Duration timeout, boolean useCookies)
        throws Exception {
        List<String> command = createYtDlpBaseCommand(useCookies);
        command.addAll(arguments);
        ExternalProcess.Result result;
        try {
            result = ExternalProcess.run(command, timeout,
                ffmpegDetectionComplete ? ffmpegProvider.environment() : Map.of());
        } catch (IOException executableFailure) {
            if (!claimAutomaticRepair()) {
                throw executableFailure;
            }
            plugin.getLogger().info("Repairing media tools after the resolver could not start...");
            toolchain.repairAsync().get(6, TimeUnit.MINUTES);
            command = createYtDlpBaseCommand(useCookies);
            command.addAll(arguments);
            return ExternalProcess.run(command, timeout,
                ffmpegDetectionComplete ? ffmpegProvider.environment() : Map.of());
        }
        if (!result.successful()) {
            YtDlpException failure = YtDlpException.fromProcess(result, useCookies);
            if (failure.reason() == YtDlpException.Reason.JAVASCRIPT_RUNTIME ||
                failure.reason() == YtDlpException.Reason.TOOL_UNAVAILABLE) {
                if (!claimAutomaticRepair()) {
                    return result;
                }
                plugin.getLogger().info("Repairing media tools after a resolver health failure...");
                toolchain.repairAsync().get(6, TimeUnit.MINUTES);
                command = createYtDlpBaseCommand(useCookies);
                command.addAll(arguments);
                return ExternalProcess.run(command, timeout,
                    ffmpegDetectionComplete ? ffmpegProvider.environment() : Map.of());
            }
        }
        return result;
    }

    private synchronized boolean claimAutomaticRepair() {
        long now = System.currentTimeMillis();
        if (now - lastAutomaticRepairMillis < TimeUnit.HOURS.toMillis(1)) {
            return false;
        }
        lastAutomaticRepairMillis = now;
        return true;
    }

    /**
     * Get video information from YouTube
     */
    public VideoInfo getVideoInfo(String videoIdOrUrl) throws Exception {
        try {
            return getVideoInfo(videoIdOrUrl, false);
        } catch (YtDlpException error) {
            if (error.reason() == YtDlpException.Reason.AUTHENTICATION_REQUIRED) {
                MediaToolchain.CookieStatus cookies = cookieStatus();
                if (cookies.usable()) {
                    plugin.getLogger().info("Media requires authentication; retrying with the configured YouTube cookies.");
                    return getVideoInfo(videoIdOrUrl, true);
                }
                if (!cookies.description().equals("Not configured")) {
                    throw YtDlpException.fromProcess(new ExternalProcess.Result(
                        1, false, "Cookie file is invalid: " + cookies.description()), true);
                }
            }
            throw error;
        }
    }

    private VideoInfo getVideoInfo(String videoIdOrUrl, boolean useCookies) throws Exception {
        if (!toolchain.isReady()) {
            throw new IllegalStateException("Media resolver is not ready");
        }
        List<String> arguments = new ArrayList<>(List.of(
            "--dump-single-json", "--no-playlist", "--", videoIdOrUrl
        ));
        ExternalProcess.Result result = executeYtDlp(arguments, Duration.ofSeconds(45), useCookies);
        String jsonString = extractJson(result.output());
        if (!result.successful() || jsonString == null) {
            throw YtDlpException.fromProcess(result, useCookies);
        }
        if (jsonString.isEmpty()) {
            throw YtDlpException.fromProcess(result, useCookies);
        }

        JSONObject json = JSON.parseObject(jsonString);
        JSONObject subtitles = json.getJSONObject("subtitles");
        List<String> subtitleLanguages = subtitles == null ? List.of() : subtitles.keySet().stream()
            .filter(language -> !language.equalsIgnoreCase("live_chat"))
            .sorted(String.CASE_INSENSITIVE_ORDER).toList();
        return new VideoInfo(
            json.getString("id"),
            json.getString("title"),
            json.getString("uploader"),
            json.getIntValue("duration"),
            useCookies,
            subtitleLanguages
        );
    }

    /**
     * Download a video from YouTube using yt-dlp
     */
    public DownloadTask downloadVideo(String rawSource, String customName, boolean convertToFps, DownloadProgressCallback callback) {
        String videoIdOrUrl = normalizeSource(rawSource);
        plugin.getMetrics().recordDownload();
        UUID downloadId = UUID.randomUUID();
        DownloadTask task = new DownloadTask(downloadId, videoIdOrUrl, customName, callback);
        activeDownloads.put(downloadId, task);

        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                if (!toolchain.isReady()) {
                    throw new IllegalStateException("Media resolver is not ready");
                }

                task.setState(DownloadState.FETCHING_INFO);
                VideoInfo videoInfo = getVideoInfo(videoIdOrUrl);
                task.setVideoInfo(videoInfo);

                task.setState(DownloadState.DOWNLOADING);

                String sourceName = customName != null ? customName :
                    (videoInfo.title == null || videoInfo.title.isBlank() ? videoInfo.id : videoInfo.title);
                String fileName = sanitizeFilename(sourceName);
                File outputFile = new File(videosDirectory, fileName + ".mp4");

                plugin.getLogger().info("Downloading video: " + videoInfo.title);

                if (convertToFps) {
                    plugin.getLogger().info("Video will be converted to 20 FPS for optimal playback");
                } else {
                    plugin.getLogger().info("FPS conversion disabled - video will keep original framerate");
                }

                ensureFfmpegDetected();
                List<String> command = createYtDlpBaseCommand(videoInfo.useCookies);
                String ytDlpFfmpegLocation = ffmpegProvider.location();
                if (ytDlpFfmpegLocation != null) {
                    command.add("--ffmpeg-location");
                    command.add(ytDlpFfmpegLocation);
                }
                command.add("-f");
                if (ffmpegProvider.available()) {
                    command.add("bestvideo[ext=mp4][height<=1080]+bestaudio[ext=m4a]/best[ext=mp4][height<=1080]/best[height<=1080]/best");
                    command.add("--merge-output-format");
                    command.add("mp4");
                } else {
                    command.add("best[ext=mp4][height<=1080]/best[height<=1080]/best");
                }
                command.add("-o");
                command.add(outputFile.getAbsolutePath());
                command.add("--no-playlist");
                command.add("--progress");
                command.add("--newline");
                command.add("--");
                command.add(videoIdOrUrl);

                ProcessBuilder pb = new ProcessBuilder(command);
                pb.redirectErrorStream(true);
                ffmpegProvider.configure(pb);
                Process process = pb.start();

                Pattern progressPattern = Pattern.compile("\\[download\\]\\s+(\\d+\\.\\d+)%");
                StringBuilder errorOutput = new StringBuilder();
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        // Capture output for debugging
                        if (line.contains("ERROR") || line.contains("WARNING")) {
                            errorOutput.append(line).append("\n");
                        }

                        Matcher matcher = progressPattern.matcher(line);
                        if (matcher.find()) {
                            int progress = (int) Double.parseDouble(matcher.group(1));
                            task.setProgress(progress);
                            if (callback != null) {
                                callback.onProgress(progress);
                            }
                        }
                    }
                }

                int exitCode = process.waitFor();

                if (exitCode == 0 && outputFile.exists()) {
                    File finalFile = outputFile;

                    // Convert video to 20 FPS if requested
                    if (convertToFps && ffmpegProvider.available()) {
                        plugin.getLogger().info("Download complete, converting to 20 FPS...");
                        if (callback != null) {
                            callback.onConversionStart("Download complete! Converting video to 20 FPS for optimal playback...");
                        }
                        task.setProgress(95);
                        if (callback != null) {
                            callback.onProgress(95);
                        }

                        try {
                            finalFile = convertVideoTo20FPS(outputFile);
                            plugin.getLogger().info("Conversion method returned file: " + finalFile.getName());
                        } catch (Exception conversionException) {
                            plugin.getLogger().log(Level.SEVERE, "Error during video conversion: ", conversionException);
                            plugin.getLogger().warning("Using original video without FPS conversion");
                        }
                    } else if (!convertToFps) {
                        plugin.getLogger().info("Download complete (FPS conversion skipped)");
                    } else {
                        plugin.getLogger().warning("Download complete, but FPS conversion was skipped because ffmpeg is unavailable.");
                    }

                    if (!videoInfo.subtitleLanguages.isEmpty()) {
                        if (callback != null) callback.onSubtitleStatus(
                            "Downloading " + videoInfo.subtitleLanguages.size() + " uploaded subtitle track(s)...");
                        try {
                            int count = downloadSubtitles(videoIdOrUrl, videoInfo.useCookies, outputFile, fileName);
                            if (callback != null) callback.onSubtitleStatus(
                                "Saved " + count + " subtitle track(s) to videos/subtitles.");
                        } catch (Exception subtitleFailure) {
                            plugin.getLogger().log(Level.WARNING,
                                "Could not download subtitles for " + outputFile.getName(), subtitleFailure);
                            if (callback != null) callback.onSubtitleStatus(
                                "Some subtitles could not be downloaded; the video is ready.");
                        }
                    }

                    task.setState(DownloadState.COMPLETED);
                    task.setDownloadedFile(finalFile);
                    if (callback != null) {
                        callback.onComplete(finalFile);
                    }
                } else {
                    String errorMsg = !errorOutput.isEmpty() ? errorOutput.toString() : "yt-dlp exited with code: " + exitCode;
                    throw YtDlpException.fromProcess(
                        new ExternalProcess.Result(exitCode, false, errorMsg), videoInfo.useCookies
                    );
                }

            } catch (Exception e) {
                task.setState(DownloadState.ERROR);
                task.setError(e);
                if (callback != null) {
                    callback.onError(e);
                }
                logYtDlpFailure("download video", videoIdOrUrl, e);
            } finally {
                activeDownloads.remove(downloadId);
            }
        });

        return task;
    }

    private int downloadSubtitles(String source, boolean useCookies, File videoFile, String baseName)
        throws Exception {
        List<String> arguments = new ArrayList<>();
        File subtitleDirectory = new File(videosDirectory, "subtitles");
        Files.createDirectories(subtitleDirectory.toPath());
        String ffmpegLocation = ffmpegProvider.location();
        if (ffmpegLocation != null) {
            arguments.addAll(List.of("--ffmpeg-location", ffmpegLocation));
        }
        arguments.addAll(List.of("--skip-download", "--write-subs", "--no-write-auto-subs",
            "--sub-langs", "all,-live_chat", "--sub-format", "srt/vtt/best",
            "--convert-subs", "srt", "-o", videoFile.getAbsolutePath(),
            "-o", "subtitle:" + new File(subtitleDirectory, baseName + ".%(ext)s").getAbsolutePath(),
            "--no-playlist", "--", source));
        ExternalProcess.Result result = executeYtDlp(arguments, Duration.ofMinutes(10), useCookies);
        if (!result.successful()) throw YtDlpException.fromProcess(result, useCookies);
        String prefix = baseName + ".";
        File[] sidecars = subtitleDirectory.listFiles((directory, name) ->
            name.regionMatches(true, 0, prefix, 0, prefix.length())
                && name.toLowerCase(Locale.ROOT).endsWith(".srt"));
        int count = sidecars == null ? 0 : (int) Arrays.stream(sidecars)
            .filter(file -> file.isFile() && file.length() > 0).count();
        if (count == 0) throw new IOException("yt-dlp did not create any playable SRT subtitles");
        return count;
    }

    /**
     * Convert a video file to 20 FPS using ffmpeg
     */
    private File convertVideoTo20FPS(File inputFile) throws Exception {
        if (!ffmpegProvider.available()) {
            plugin.getLogger().warning("ffmpeg not available, skipping framerate conversion");
            return inputFile;
        }

        // Try multiple codecs in order of preference
        String[] codecsToTry = {"mpeg4", "h264", "libx264", "libx265"};

        for (String codec : codecsToTry) {
            try {
                File result = tryConvertWithCodec(inputFile, codec);
                if (result != null) {
                    return result;
                }
            } catch (Exception e) {
                plugin.getLogger().info("Codec " + codec + " failed, trying next...");
            }
        }

        // All codecs failed
        plugin.getLogger().warning("Failed to convert video to 20 FPS with any available codec");
        plugin.getLogger().warning("JavaCV's ffmpeg build may not support video encoding. Using original video.");
        plugin.getLogger().warning("Video playback may not be optimal at original framerate");
        return inputFile;
    }

    /**
     * Try to convert video with a specific codec
     */
    private File tryConvertWithCodec(File inputFile, String codec) throws Exception {
        File tempOutput = new File(inputFile.getParent(), inputFile.getName() + ".temp.mp4");

        plugin.getLogger().info("Trying to convert with codec: " + codec);

        // ffmpeg command to convert to 20 FPS
        List<String> command = new ArrayList<>();
        command.add(ffmpegProvider.executable());
        command.add("-i");
        command.add(inputFile.getAbsolutePath());
        command.add("-r");
        command.add("20");
        command.add("-c:v");
        command.add(codec);

        if (codec.contains("264") || codec.contains("265")) {
            command.add("-crf");
            command.add("23");  // Constant rate factor for h264/h265
        } else {
            command.add("-qscale:v");
            command.add("5");
        }

        command.add("-c:a");
        command.add("copy");
        command.add("-y");
        command.add(tempOutput.getAbsolutePath());

        ProcessBuilder pb = new ProcessBuilder(command);
        pb.redirectErrorStream(true);
        ffmpegProvider.configure(pb);
        Process process = pb.start();

        StringBuilder output = new StringBuilder();
        boolean hasError = false;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
            String line;
            while ((line = reader.readLine()) != null) {
                output.append(line).append("\n");
                if (line.toLowerCase().contains("error") || line.toLowerCase().contains("encoder")) {
                    plugin.getLogger().warning("ffmpeg: " + line);
                    hasError = true;
                }
            }
        }

        int exitCode = process.waitFor();

        plugin.getLogger().info("ffmpeg exit code: " + exitCode + ", temp file exists: " + tempOutput.exists() +
                              ", temp file size: " + (tempOutput.exists() ? tempOutput.length() : 0));

        if (exitCode == 0 && tempOutput.exists() && tempOutput.length() > 0) {
            plugin.getLogger().info("Conversion successful, replacing original file...");
            try {
                Files.move(tempOutput.toPath(), inputFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
                plugin.getLogger().info("Successfully converted video to 20 FPS using codec: " + codec);
                return inputFile;
            } catch (Exception e) {
                plugin.getLogger().warning("Failed to replace file: " + e.getMessage());

                // manual delete and rename with retry because Windows can be stubborn about file locks
                int retries = 3;
                for (int i = 0; i < retries; i++) {
                    try {
                        if (inputFile.exists() && !inputFile.delete()) {
                            Thread.sleep(100);
                            continue;
                        }
                        if (tempOutput.renameTo(inputFile)) {
                            plugin.getLogger().info("Successfully converted video to 20 FPS using codec: " + codec);
                            return inputFile;
                        }
                        Thread.sleep(100);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }

                plugin.getLogger().warning("Could not replace original file after conversion. Keeping temp file.");
                return tempOutput; // Return temp file if we can't replace
            }
        } else {
            // This codec failed
            if (hasError || exitCode != 0) {
                plugin.getLogger().info("Codec " + codec + " conversion failed (exit code: " + exitCode + ")");
            }
            if (tempOutput.exists()) {
                tempOutput.delete();
            }
            return null;
        }
    }


    private String sanitizeFilename(String name) {
        if (name == null || name.isBlank()) {
            return "video";
        }
        String sanitized = name.replaceAll("[^a-zA-Z0-9.-]", "_");
        sanitized = sanitized.replaceAll("^\\.+", "");
        if (sanitized.isBlank()) {
            sanitized = "video";
        }
        if (sanitized.length() > 200) {
            sanitized = sanitized.substring(0, 200);
        }
        return sanitized;
    }

    /** Where the ffmpeg in use comes from, or null if detection has not run yet. */
    public String ffmpegSource() {
        return ffmpegDetectionComplete ? ffmpegProvider.source() : null;
    }

    public boolean isReady() {
        return toolchain.isReady();
    }

    public List<String> createYtDlpBaseCommand() {
        return createYtDlpBaseCommand(false);
    }

    public List<String> createYtDlpBaseCommand(boolean useCookies) {
        return toolchain.baseCommand(useCookies);
    }

    ExternalProcess.Result executeResolver(List<String> arguments, Duration timeout, boolean useCookies)
        throws Exception {
        return executeYtDlp(arguments, timeout, useCookies);
    }

    MediaToolchain.CookieStatus cookieStatus() {
        return toolchain.cookieStatus();
    }

    public boolean hasUsableCookies() {
        return toolchain.cookieStatus().usable();
    }

    public String cookieStatusDescription() {
        return toolchain.cookieStatus().description();
    }

    public String ytDlpVersion() {
        return toolchain.ytDlpVersion();
    }

    public String jsRuntimeVersion() {
        return toolchain.jsRuntimeVersion();
    }

    public String initializationFailure() {
        return toolchain.failureMessage();
    }

    public boolean isInitializing() {
        return toolchain.isInitializing();
    }

    public String userMessage(Throwable error) {
        Throwable root = rootCause(error);
        if (root instanceof YtDlpException ytDlp) {
            return ytDlp.getMessage();
        }
        return "The media service is currently unavailable. Please try again shortly.";
    }

    public void logYtDlpFailure(String operation, String source, Throwable error) {
        Throwable root = rootCause(error);
        if (root instanceof YtDlpException ytDlp) {
            plugin.getLogger().warning("Failed to " + operation + " (" + ytDlp.reason() + ") for " + source +
                ": " + summarizeDiagnostics(ytDlp.diagnostics()));
        } else {
            plugin.getLogger().log(Level.WARNING, "Failed to " + operation + " for " + source, root);
        }
    }

    private String extractJson(String output) {
        if (output == null) {
            return null;
        }
        return output.lines().map(String::trim)
            .filter(line -> line.startsWith("{") && line.endsWith("}"))
            .reduce((first, second) -> second)
            .orElse(null);
    }

    private static Throwable rootCause(Throwable error) {
        Throwable current = error;
        while (current.getCause() != null &&
            (current instanceof java.util.concurrent.CompletionException ||
                current instanceof java.util.concurrent.ExecutionException)) {
            current = current.getCause();
        }
        return current;
    }

    private static String rootMessage(Throwable error) {
        Throwable root = rootCause(error);
        return root.getMessage() == null ? root.getClass().getSimpleName() : root.getMessage();
    }

    private static String summarizeDiagnostics(String diagnostics) {
        if (diagnostics == null || diagnostics.isBlank()) {
            return "no diagnostic output";
        }
        String summary = diagnostics.lines().map(String::trim).filter(line -> !line.isBlank())
            .reduce((first, second) -> second).orElse("no diagnostic output");
        return summary.length() > 500 ? summary.substring(0, 500) + "..." : summary;
    }

    public static class VideoInfo {
        public final String id;
        public final String title;
        public final String uploader;
        public final int duration;
        public final List<String> subtitleLanguages;
        private final boolean useCookies;

        public VideoInfo(String id, String title, String uploader, int duration, boolean useCookies,
                         List<String> subtitleLanguages) {
            this.id = id;
            this.title = title;
            this.uploader = uploader;
            this.duration = duration;
            this.useCookies = useCookies;
            this.subtitleLanguages = List.copyOf(subtitleLanguages);
        }
    }
}

