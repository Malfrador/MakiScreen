package de.erethon.mccinema;

import io.papermc.paper.plugin.loader.PluginClasspathBuilder;
import io.papermc.paper.plugin.loader.PluginLoader;
import io.papermc.paper.plugin.loader.library.impl.MavenLibraryResolver;
import org.eclipse.aether.artifact.DefaultArtifact;
import org.eclipse.aether.graph.Dependency;
import org.eclipse.aether.graph.Exclusion;
import org.eclipse.aether.repository.RemoteRepository;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Locale;
import java.util.Properties;

/**
 * Resolves JavaCV, JavaCPP and FFmpeg at startup instead of shading them. The native libraries are about
 * 25 MB per platform, so only the classifier for the host platform is downloaded (and cached by Paper).
 * <p>
 * Runs before the plugin is constructed and in a separate classloader: it must not touch Bukkit or any of
 * the libraries it resolves.
 */
@SuppressWarnings("UnstableApiUsage")
public final class MCCinemaLoader implements PluginLoader {

    private static final String GROUP = "org.bytedeco";
    // javacv's POM depends on dozens of unrelated modules (OpenCV, Tesseract, ...); only take what we list.
    private static final List<Exclusion> NO_TRANSITIVES = List.of(new Exclusion("*", "*", "*", "*"));

    @Override
    public void classloader(PluginClasspathBuilder classpathBuilder) {
        Properties versions = loadVersions();
        String javacv = versions.getProperty("javacv.version");
        String ffmpeg = versions.getProperty("ffmpeg.version");

        MavenLibraryResolver resolver = new MavenLibraryResolver();
        resolver.addRepository(new RemoteRepository.Builder(
            "central", "default", MavenLibraryResolver.MAVEN_CENTRAL_DEFAULT_MIRROR
        ).build());
        boolean needed = false;

        // The fat jar (./gradlew fatJar) bundles some or all of these; only download what is missing.
        if (!bundled("org/bytedeco/javacv/FFmpegFrameGrabber.class")) {
            add(resolver, "javacv", javacv, null);
            add(resolver, "javacpp", javacv, null);
            add(resolver, "ffmpeg", ffmpeg, null);
            needed = true;
        }

        String platform = nativePlatform();
        if (platform == null) {
            classpathBuilder.getContext().getLogger().warn(
                "No FFmpeg natives are available for {} / {}; video decoding will not work on this platform.",
                System.getProperty("os.name"), System.getProperty("os.arch"));
        } else {
            if (!bundled("org/bytedeco/javacpp/" + platform + "/")) {
                add(resolver, "javacpp", javacv, platform);
                needed = true;
            }
            if (!bundled("org/bytedeco/ffmpeg/" + platform + "/")) {
                add(resolver, "ffmpeg", ffmpeg, platform);
                needed = true;
            }
        }

        if (needed) {
            classpathBuilder.addLibrary(resolver);
        }
    }

    private boolean bundled(String resource) {
        return getClass().getClassLoader().getResource(resource) != null;
    }

    private static void add(MavenLibraryResolver resolver, String artifact, String version, String classifier) {
        DefaultArtifact coordinates = new DefaultArtifact(GROUP, artifact, classifier == null ? "" : classifier,
            "jar", version);
        resolver.addDependency(new Dependency(coordinates, null, false, NO_TRANSITIVES));
    }

    /** Maps the JVM's OS/architecture to a JavaCPP platform classifier, or null if FFmpeg has no build for it. */
    static String nativePlatform() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);

        String osName;
        if (os.contains("win")) {
            osName = "windows";
        } else if (os.contains("mac") || os.contains("darwin")) {
            osName = "macosx";
        } else if (os.contains("linux")) {
            osName = "linux";
        } else {
            return null;
        }

        String archName = switch (arch) {
            case "amd64", "x86_64", "x64" -> "x86_64";
            case "aarch64", "arm64" -> "arm64";
            case "ppc64le" -> "ppc64le";
            default -> null;
        };
        if (archName == null) {
            return null;
        }

        // Platforms FFmpeg 6.1.1 / JavaCPP 1.5.10 publish natives for on Maven Central (no 32-bit builds).
        String platform = osName + "-" + archName;
        return switch (platform) {
            case "windows-x86_64", "linux-x86_64", "linux-arm64", "linux-ppc64le",
                 "macosx-x86_64", "macosx-arm64" -> platform;
            default -> null;
        };
    }

    private Properties loadVersions() {
        Properties properties = new Properties();
        try (InputStream input = getClass().getClassLoader().getResourceAsStream("mccinema-libraries.properties")) {
            if (input == null) {
                throw new IllegalStateException("mccinema-libraries.properties is missing from the plugin jar");
            }
            properties.load(input);
        } catch (IOException e) {
            throw new IllegalStateException("Could not read mccinema-libraries.properties", e);
        }
        return properties;
    }
}
