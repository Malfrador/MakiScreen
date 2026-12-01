package de.erethon.mccinema.download;

import de.erethon.mccinema.MCCinema;
import org.bytedeco.javacpp.Loader;

import java.io.File;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

final class FfmpegProvider {

    private final MCCinema plugin;
    private String executable;
    private String location;
    private Map<String, String> environment = Map.of();
    private String source = "None";

    private final File managedExecutable;

    FfmpegProvider(MCCinema plugin, File managedExecutable) {
        this.plugin = plugin;
        this.managedExecutable = managedExecutable;
    }

    /**
     * Picks the first working ffmpeg, in this order: the configured youtube.tools.ffmpeg-path, a static build
     * previously downloaded into the tools directory, the bundled JavaCV build, and finally ffmpeg from PATH.
     */
    void detect() {
        String platform = Loader.getPlatform();
        String executableName = platform.startsWith("windows") ? "ffmpeg.exe" : "ffmpeg";

        String configured = plugin.getConfig().getString("youtube.tools.ffmpeg-path", "");
        if (configured != null && !configured.isBlank()) {
            File custom = new File(configured.strip());
            if (custom.isDirectory()) {
                custom = new File(custom, executableName);
            }
            String failure = healthCheck(custom);
            if (failure == null) {
                use(custom);
                source = "Configured path";
                plugin.getLogger().info("Using configured ffmpeg executable: " + executable);
                return;
            }
            plugin.getLogger().warning("Configured ffmpeg (youtube.tools.ffmpeg-path) is not usable: " + failure);
        }

        if (managedExecutable != null && managedExecutable.isFile()) {
            String failure = healthCheck(managedExecutable);
            if (failure == null) {
                use(managedExecutable);
                source = "Downloaded static build";
                plugin.getLogger().info("Using downloaded static ffmpeg executable");
                return;
            }
            plugin.getLogger().warning("Downloaded static ffmpeg is not usable: " + failure);
        }

        try {
            File[] resources = Loader.cacheResources("org/bytedeco/ffmpeg/" + platform + "/");
            File bundled = findExecutable(resources, executableName);
            if (bundled != null) {
                if (!platform.startsWith("windows")) {
                    bundled.setExecutable(true, true);
                }
                Map<String, String> nativeEnvironment = nativeLibraryEnvironment(platform, bundled.getParentFile());
                ExternalProcess.Result result = ExternalProcess.run(
                    List.of(bundled.getAbsolutePath(), "-version"), Duration.ofSeconds(10), nativeEnvironment
                );
                if (result.successful()) {
                    executable = bundled.getAbsolutePath();
                    location = bundled.getParentFile().getAbsolutePath();
                    environment = nativeEnvironment;
                    source = "Bundled";
                    plugin.getLogger().info("Using bundled JavaCV ffmpeg executable");
                    return;
                }
                String failure = firstLine(result.output());
                plugin.getLogger().warning("Bundled ffmpeg health check failed: " + failure);
                if (failure.contains("error while loading shared libraries")) {
                    plugin.getLogger().info("The bundled ffmpeg needs system libraries that are missing on this host "
                        + "(common in headless containers). MCCinema will download a static ffmpeg build instead "
                        + "once media tool downloads are allowed.");
                }
            }
        } catch (Throwable error) {
            plugin.getLogger().warning("Could not prepare bundled ffmpeg: " + concise(error));
        }

        try {
            ExternalProcess.Result system = ExternalProcess.run(
                List.of(executableName, "-version"), Duration.ofSeconds(10)
            );
            if (system.successful()) {
                executable = executableName;
                location = null;
                environment = Map.of();
                source = "System PATH";
                plugin.getLogger().info("Using ffmpeg from PATH");
                return;
            }
        } catch (Exception ignored) {
        }

        executable = null;
        location = null;
        environment = Map.of();
        source = "None";
    }

    String source() {
        return source;
    }

    /** Returns null if the executable runs, otherwise a short failure description. */
    private String healthCheck(File candidate) {
        try {
            ExternalProcess.Result result = ExternalProcess.run(
                List.of(candidate.getAbsolutePath(), "-version"), Duration.ofSeconds(10)
            );
            return result.successful() ? null : firstLine(result.output());
        } catch (Exception error) {
            return concise(error);
        }
    }

    private void use(File candidate) {
        executable = candidate.getAbsolutePath();
        location = candidate.getParentFile() == null ? null : candidate.getParentFile().getAbsolutePath();
        environment = Map.of();
    }

    private File findExecutable(File[] resources, String name) {
        if (resources == null) {
            return null;
        }
        for (File resource : resources) {
            if (resource != null && resource.isFile() && resource.getName().equalsIgnoreCase(name)) {
                return resource;
            }
            if (resource != null && resource.isDirectory()) {
                File child = new File(resource, name);
                if (child.isFile()) {
                    return child;
                }
            }
        }
        return null;
    }

    private Map<String, String> nativeLibraryEnvironment(String platform, File directory) {
        if (directory == null || platform.startsWith("windows")) {
            return Map.of();
        }
        String variable = platform.startsWith("macosx") ? "DYLD_LIBRARY_PATH" : "LD_LIBRARY_PATH";
        String existing = System.getenv(variable);
        String value = directory.getAbsolutePath();
        if (existing != null && !existing.isBlank()) {
            value += File.pathSeparator + existing;
        }
        Map<String, String> result = new HashMap<>();
        result.put(variable, value);
        return Map.copyOf(result);
    }

    void configure(ProcessBuilder builder) {
        builder.environment().putAll(environment);
    }

    String executable() {
        return executable;
    }

    String ffprobeExecutable() {
        if (executable == null) return null;
        String name = Loader.getPlatform().startsWith("windows") ? "ffprobe.exe" : "ffprobe";
        File sibling = new File(executable).getParentFile();
        return sibling == null ? name : new File(sibling, name).getAbsolutePath();
    }

    String location() {
        return location;
    }

    Map<String, String> environment() {
        return environment;
    }

    boolean available() {
        return executable != null;
    }

    private static String firstLine(String output) {
        if (output == null) {
            return "no output";
        }
        return output.lines().map(String::strip).filter(line -> !line.isBlank()).findFirst().orElse("no output");
    }

    private static String concise(Throwable error) {
        String message = error.getMessage();
        return message == null || message.isBlank() ? error.getClass().getSimpleName() : message;
    }
}
