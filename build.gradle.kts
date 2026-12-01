import net.minecrell.pluginyml.bukkit.BukkitPluginDescription
import net.minecrell.pluginyml.paper.PaperPluginDescription

repositories {
    maven("https://repo.papermc.io/repository/maven-public/")
    maven("https://eldonexus.de/repository/maven-public/")
    maven("https://jitpack.io")
    maven("https://repo.viaversion.com")
    mavenCentral()
}
plugins {
    `java-library`
    id("io.papermc.paperweight.userdev") version "2.0.0-beta.21"
    id("xyz.jpenilla.run-paper") version "3.0.2"
    id("com.gradleup.shadow") version "9.3.1"
    id("net.minecrell.plugin-yml.paper") version "0.6.0"
}

group = "cat.maki.makiscreen"
version = "2.5.2"

// JavaCV/FFmpeg are not shaded: MCCinemaLoader resolves them at startup through Paper's library loader,
// downloading only the native classifier for the host platform. Keep these in sync with the loader via
// the generated mccinema-libraries.properties resource.
val javacvVersion = "1.5.10"
val ffmpegVersion = "6.1.1-$javacvVersion"

// Native platforms bundled into the fat jar (./gradlew fatJar), e.g. -PfatPlatforms=linux-x86_64,linux-arm64
val fatPlatforms = (findProperty("fatPlatforms") as String? ?: "linux-x86_64,windows-x86_64")
    .split(",").map { it.trim() }.filter { it.isNotEmpty() }

// JavaCV/FFmpeg jars bundled into the fat jar for servers without internet access.
val bundledMedia: Configuration by configurations.creating {
    isTransitive = false
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(25))
}

dependencies {
    paperweight.paperDevBundle("26.3.build.+")
    compileOnly("net.strokkur.commands:annotations-paper:2.3.0")
    annotationProcessor("net.strokkur.commands:processor-paper:2.3.0")
    compileOnly("com.viaversion:viaversion-api:5.12.1")
    // FFmpeg (resolved at runtime by MCCinemaLoader, see above)
    compileOnly("org.bytedeco:javacv:$javacvVersion") { isTransitive = false }
    compileOnly("org.bytedeco:ffmpeg:$ffmpegVersion") { isTransitive = false }
    compileOnly("org.bytedeco:javacpp:$javacvVersion") { isTransitive = false }
    //  yt-dlp output parsing
    implementation("com.alibaba:fastjson:1.2.83")
    // Metrics (https://bstats.org/plugin/bukkit/MCCinema/35814)
    implementation("org.bstats:bstats-bukkit:3.2.1")

    bundledMedia("org.bytedeco:javacv:$javacvVersion")
    bundledMedia("org.bytedeco:javacpp:$javacvVersion")
    bundledMedia("org.bytedeco:ffmpeg:$ffmpegVersion")
    fatPlatforms.forEach { platform ->
        bundledMedia("org.bytedeco:javacpp:$javacvVersion:$platform")
        bundledMedia("org.bytedeco:ffmpeg:$ffmpegVersion:$platform")
    }
}

// The film benchmark decodes video directly, so tests need JavaCV and its natives on the classpath.
configurations.testImplementation { extendsFrom(bundledMedia) }

paperweight {
    javaLauncher = javaToolchains.launcherFor {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

tasks {
    assemble {
        dependsOn(shadowJar)
    }

    compileJava {
        options.encoding = "UTF-8"
        options.release.set(25)
    }

    processResources {
        val properties = mapOf("javacvVersion" to javacvVersion, "ffmpegVersion" to ffmpegVersion)
        inputs.properties(properties)
        filesMatching("mccinema-libraries.properties") {
            expand(properties)
        }
    }

    runServer {
        minecraftVersion("26.3")
    }

    reobfJar {
        outputJar.set(layout.buildDirectory.file("libs/MCCinema-${project.version}.jar"))
    }

    shadowJar {
        archiveClassifier.set("all")

        dependencies {
            include(dependency("com.alibaba:fastjson:.*"))
            include(dependency("org.bstats:.*"))
        }

        relocate("org.bstats", "de.erethon.mccinema.bstats")

        mergeServiceFiles()
    }

    // Same as shadowJar, plus JavaCV/FFmpeg and the natives for fatPlatforms. MCCinemaLoader detects what is
    // bundled and only downloads what is missing (e.g. natives for a platform that isn't included).
    register<Jar>("fatJar") {
        group = "build"
        description = "Builds a jar that bundles JavaCV/FFmpeg for: " + fatPlatforms.joinToString()
        archiveClassifier.set("fat")
        dependsOn(shadowJar)
        from(shadowJar.flatMap { it.archiveFile }.map { zipTree(it) })
        from(bundledMedia.elements.map { jars -> jars.map { zipTree(it) } }) {
            exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "**/module-info.class")
        }
        duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    }

    paper {
        load = BukkitPluginDescription.PluginLoadOrder.STARTUP
        main = "de.erethon.mccinema.MCCinema"
        loader = "de.erethon.mccinema.MCCinemaLoader"
        apiVersion = "26.2" // Lowest supported API version
        serverDependencies {
            register("ViaVersion") {
                required = false
                load = PaperPluginDescription.RelativeLoadOrder.BEFORE
                joinClasspath = true
            }
        }
        authors = listOf("Maki", "Malfrador")
        name = "MCCinema"
        version = project.version.toString()

        permissions {
            register("mccinema.create") {
                description = "Allows creating screens"
                default = BukkitPluginDescription.Permission.Default.OP
            }
            register("mccinema.delete") {
                description = "Allows deleting screens"
                default = BukkitPluginDescription.Permission.Default.OP
            }
            register("mccinema.play") {
                description = "Allows playing videos"
                default = BukkitPluginDescription.Permission.Default.OP
            }
            register("mccinema.play.external") {
                description = "Allows playing media from paths outside the plugin folder"
                default = BukkitPluginDescription.Permission.Default.OP
            }
            register("mccinema.control") {
                description = "Allows pause/resume/stop/seek"
                default = BukkitPluginDescription.Permission.Default.OP
            }
            register("mccinema.crop") {
                description = "Allows editing persisted video crop settings"
                default = BukkitPluginDescription.Permission.Default.OP
            }
            register("mccinema.subtitle") {
                description = "Allows choosing personal action-bar subtitles"
                default = BukkitPluginDescription.Permission.Default.TRUE
            }
            register("mccinema.subtitle.admin") {
                description = "Allows saving screen subtitles for a video"
                default = BukkitPluginDescription.Permission.Default.OP
            }
            register("mccinema.download") {
                description = "Allows downloading videos from YouTube"
                default = BukkitPluginDescription.Permission.Default.OP
            }
            register("mccinema.media") {
                description = "Allows viewing and retrying media tool diagnostics"
                default = BukkitPluginDescription.Permission.Default.OP
            }
            register("mccinema.list") {
                description = "Allows listing screens and videos"
                default = BukkitPluginDescription.Permission.Default.TRUE
            }
            register("mccinema.info") {
                description = "Allows viewing screen info"
                default = BukkitPluginDescription.Permission.Default.TRUE
            }
            register("mccinema.reload") {
                description = "Allows reloading MCCinema config"
                default = BukkitPluginDescription.Permission.Default.OP
            }
            register("mccinema.debug") {
                description = "Allows viewing and changing playback diagnostics"
                default = BukkitPluginDescription.Permission.Default.OP
            }
            register("mccinema.help") {
                description = "Allows viewing help"
                default = BukkitPluginDescription.Permission.Default.TRUE
            }
        }
    }
}
