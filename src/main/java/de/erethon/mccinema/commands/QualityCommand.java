package de.erethon.mccinema.commands;

import de.erethon.mccinema.MCCinema;
import de.erethon.mccinema.screen.Screen;
import de.erethon.mccinema.video.FrameProcessor;
import de.erethon.mccinema.video.PacketDispatcher;
import de.erethon.mccinema.video.VideoPlayer;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.command.CommandSender;

import java.util.Locale;

public class QualityCommand {

    private static final MiniMessage MM = MiniMessage.miniMessage();
    private final MCCinema plugin = MCCinema.getInstance();


    public void apply(CommandSender sender, Screen screen, QualityPreset preset) {
        VideoPlayer videoPlayer = plugin.getVideoPlayer(screen);
        String screenName = screen.getName();
        screen.setQualityPreset(preset.name());
        plugin.getScreenManager().saveScreens();

        if (videoPlayer != null) {
            applyPreset(videoPlayer, preset);
            sender.sendMessage(MM.deserialize("<green>Applied and saved quality preset <white>" + preset.name().toLowerCase(Locale.ROOT) + "</white> for screen <white>" + screenName + "</white>."));
        } else {
            sender.sendMessage(MM.deserialize("<green>Saved quality preset <white>" + preset.name().toLowerCase(Locale.ROOT) + "</white> for screen <white>" + screenName + "</white>."));
            sender.sendMessage(MM.deserialize("<gray>It will be applied the next time playback starts."));
        }
        showCurrentSettings(sender, videoPlayer, screen);
    }

    public void show(CommandSender sender, Screen screen) {
        showCurrentSettings(sender, plugin.getVideoPlayer(screen), screen);
    }

    public static void applyBalancedPreset(VideoPlayer videoPlayer) {
        applyPreset(videoPlayer, QualityPreset.BALANCED);
    }

    public static void applyScreenPreset(VideoPlayer videoPlayer, Screen screen) {
        QualityPreset preset = QualityPreset.fromInput(screen.getQualityPreset());
        applyPreset(videoPlayer, preset != null ? preset : QualityPreset.BALANCED);
    }

    private static void applyPreset(VideoPlayer videoPlayer, QualityPreset preset) {
        FrameProcessor processor = videoPlayer.getFrameProcessor();
        PacketDispatcher dispatcher = videoPlayer.getPacketDispatcher();

        switch (preset) {
            case QUALITY -> {
                processor.setFilmHighPrecision(true);
                processor.setFilmFlatFilter(0, 1);
                processor.setDitheringMode(FrameProcessor.DitheringMode.ATKINSON);
                processor.setErrorDiffusionStrength(0.92f);
                processor.setErrorThreshold(2);
                processor.setUseTemporalDithering(false);
                processor.setTemporalThreshold(3);
                processor.setErrorQuantizationBits(1);
                processor.setAdaptiveTuningEnabled(false);

                dispatcher.setPatchStrategy(PacketDispatcher.PatchStrategy.BOUNDING_BOX);
                dispatcher.setFullUpdateThresholdPercent(68);
                dispatcher.setMultiRegionBlockSize(16);
                dispatcher.setMaxPatchesPerTile(8);
                dispatcher.setMinPatchArea(32);
                dispatcher.setUseEntropyFiltering(false);
                dispatcher.setUseSpatialDownsampling(false);
                dispatcher.setBandwidthTargetEnabled(false);
                dispatcher.setBandwidthTargetBytesPerSecond(1000L * 1024L * 1024L);
            }
            case BALANCED -> {
                processor.setFilmHighPrecision(false);
                processor.setFilmFlatFilter(8, 4);
                processor.setDitheringMode(FrameProcessor.DitheringMode.FLOYD_STEINBERG);
                processor.setErrorDiffusionStrength(0.78f);
                processor.setErrorThreshold(4);
                processor.setUseTemporalDithering(false);
                processor.setTemporalThreshold(5);
                processor.setErrorQuantizationBits(2);
                processor.setAdaptiveTuningEnabled(true);

                dispatcher.setPatchStrategy(PacketDispatcher.PatchStrategy.MULTI_REGION);
                dispatcher.setFullUpdateThresholdPercent(82);
                dispatcher.setMultiRegionBlockSize(8);
                dispatcher.setMaxPatchesPerTile(24);
                dispatcher.setMinPatchArea(16);
                dispatcher.setUseEntropyFiltering(true);
                dispatcher.setMinUniqueColorsThreshold(3);
                dispatcher.setUseSpatialDownsampling(false);
                dispatcher.setBandwidthTargetEnabled(true);
                dispatcher.setBandwidthTargetBytesPerSecond(32L * 1024L * 1024L);
            }
            case PERFORMANCE -> {
                processor.setFilmHighPrecision(false);
                processor.setFilmFlatFilter(12, 8);
                processor.setDitheringMode(FrameProcessor.DitheringMode.FLOYD_STEINBERG_REDUCED);
                processor.setErrorDiffusionStrength(0.60f);
                processor.setErrorThreshold(14);
                processor.setUseTemporalDithering(true);
                processor.setTemporalThreshold(14);
                processor.setErrorQuantizationBits(4);
                processor.setAdaptiveTuningEnabled(true);

                dispatcher.setPatchStrategy(PacketDispatcher.PatchStrategy.MULTI_REGION);
                dispatcher.setFullUpdateThresholdPercent(92);
                dispatcher.setMultiRegionBlockSize(4);
                dispatcher.setMaxPatchesPerTile(48);
                dispatcher.setMinPatchArea(8);
                dispatcher.setUseEntropyFiltering(true);
                dispatcher.setMinUniqueColorsThreshold(4);
                dispatcher.setUseSpatialDownsampling(true);
                dispatcher.setBandwidthTargetEnabled(true);
                dispatcher.setBandwidthTargetBytesPerSecond(20L * 1024L * 1024L);
            }
        }
        videoPlayer.refreshImageScalingQuality();
    }

    private void showCurrentSettings(CommandSender sender, VideoPlayer videoPlayer, Screen screen) {
        String screenName = screen.getName();
        sender.sendMessage(MM.deserialize("<gold>===== Video Preset Status for <white>" + screenName + "</white> ====="));
        sender.sendMessage(MM.deserialize("<gray>Saved preset: <white>" + screen.getQualityPreset().toLowerCase(Locale.ROOT) + "</white>"));

        if (videoPlayer == null) {
            sender.sendMessage(MM.deserialize("<gray>No active video player. Saved preset will apply on next playback."));
            return;
        }

        FrameProcessor processor = videoPlayer.getFrameProcessor();
        PacketDispatcher dispatcher = videoPlayer.getPacketDispatcher();

        sender.sendMessage(MM.deserialize("<gray>Dither: <white>" + processor.getDitheringMode() + "</white> | Diffusion: <white>" + String.format("%.2f", processor.getErrorDiffusionStrength()) + "</white> | ErrThr: <white>" + processor.getErrorThreshold() + "</white>"));
        sender.sendMessage(MM.deserialize("<gray>Temporal: <white>" + (processor.isUsingTemporalDithering() ? "ON" : "OFF") + "</white> | TThr: <white>" + processor.getTemporalThreshold() + "</white> | Quant: <white>" + processor.getErrorQuantizationBits() + "</white> | Adaptive: <white>" + (processor.isAdaptiveTuningEnabled() ? "ON" : "OFF") + "</white>"));
        sender.sendMessage(MM.deserialize("<gray>Patching: <white>" + dispatcher.getPatchStrategy() + "</white> | FullThr: <white>" + dispatcher.getFullUpdateThresholdPercent() + "%</white> | Block: <white>" + dispatcher.getMultiRegionBlockSize() + "</white> | MaxPatches: <white>" + dispatcher.getMaxPatchesPerTile() + "</white>"));
        sender.sendMessage(MM.deserialize("<gray>MinArea: <white>" + dispatcher.getMinPatchArea() + "</white> | Entropy: <white>" + (dispatcher.isUseEntropyFiltering() ? "ON" : "OFF") + "</white> | Spatial: <white>" + (dispatcher.isUseSpatialDownsampling() ? "ON" : "OFF") + "</white>"));
        sender.sendMessage(MM.deserialize("<gray>BW Target: <white>" + (dispatcher.isBandwidthTargetEnabled() ? formatBytes(dispatcher.getBandwidthTargetBytesPerSecond()) + "/s" : "OFF") + "</white>"));
        if (processor.isExperimentalFilm()) {
            int range = processor.getFilmFlatRange();
            sender.sendMessage(MM.deserialize("<gray>Film precision: <white>"
                + (processor.isFilmHighPrecision() ? "HIGH" : "ADAPTIVE")
                + "</white> | Temporal tolerance: <white>"
                + processor.getFilmTemporalTolerance() + "</white>"));
            sender.sendMessage(MM.deserialize("<gray>Film flat filtering: <white>"
                + (range == 0 ? "OFF" : "range " + range + ", color step "
                    + processor.getFilmFlatColorStep()) + "</white>"));
        }
    }

    private static String formatBytes(long bytes) {
        if (bytes < 1024) {
            return bytes + "B";
        }
        if (bytes < 1024 * 1024) {
            return String.format("%.1fKiB", bytes / 1024.0);
        }
        return String.format("%.1fMiB", bytes / (1024.0 * 1024.0));
    }

    enum QualityPreset {
        QUALITY,
        BALANCED,
        PERFORMANCE;

        private static QualityPreset fromInput(String input) {
            if (input == null || input.isBlank()) {
                return null;
            }
            String normalized = input.trim().toUpperCase(Locale.ROOT).replace('-', '_');
            try {
                return QualityPreset.valueOf(normalized);
            } catch (IllegalArgumentException ignored) {
                return null;
            }
        }
    }
}

