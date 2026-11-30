package de.erethon.mccinema.commands;

import de.erethon.mccinema.commands.arguments.AspectRatioArgument;
import de.erethon.mccinema.commands.arguments.DownloadRequestArgument;
import de.erethon.mccinema.commands.arguments.PlayRequestArgument;
import de.erethon.mccinema.commands.arguments.ScreenArgument;
import de.erethon.mccinema.commands.arguments.SeekTimeArgument;
import de.erethon.mccinema.screen.AspectRatio;
import de.erethon.mccinema.screen.Screen;
import net.strokkur.commands.Command;
import net.strokkur.commands.Executes;
import net.strokkur.commands.Literal;
import net.strokkur.commands.arguments.IntArg;
import net.strokkur.commands.arguments.StringArg;
import net.strokkur.commands.paper.Description;
import net.strokkur.commands.paper.Executor;
import net.strokkur.commands.paper.arguments.CustomArg;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import static net.strokkur.commands.arguments.StringArgType.GREEDY;

@Command("mcc")
@Description("Manage MCCinema screens and playback")
public final class MCCCommand {

    private final CropCommand crop = new CropCommand();
    private final DebugCommand debug = new DebugCommand();
    private final DeleteCommand delete = new DeleteCommand();
    private final DownloadCommand download = new DownloadCommand();
    private final HelpCommand help = new HelpCommand();
    private final InfoCommand info = new InfoCommand();
    private final ListCommand list = new ListCommand();
    private final MediaCommand media = new MediaCommand();
    private final PauseCommand pause = new PauseCommand();
    private final PlayCommand play = new PlayCommand();
    private final QualityCommand quality = new QualityCommand();
    private final ReloadCommand reload = new ReloadCommand();
    private final ResumeCommand resume = new ResumeCommand();
    private final ScreenCreateCommand create = new ScreenCreateCommand();
    private final SeekCommand seek = new SeekCommand();
    private final StopCommand stop = new StopCommand();
    private final SubtitleCommand subtitle = new SubtitleCommand();

    @Executes
    void root(CommandSender sender) {
        if (!hasPermission(sender, "mccinema.help")) return;
        help.onExecute(sender);
    }

    @Executes
    void help(CommandSender sender, @Literal({"help", "?"}) String subcommand) {
        if (!hasPermission(sender, "mccinema.help")) return;
        help.onExecute(sender);
    }

    @Executes
    void create(@Executor Player player, @Literal({"create", "new", "add"}) String subcommand, String name) {
        if (!hasPermission(player, "mccinema.create")) return;
        create.onExecute(player, name);
    }

    @Executes
    void createWithAspect(@Executor Player player, @Literal({"create", "new", "add"}) String subcommand,
                          String name, @CustomArg(AspectRatioArgument.class) AspectRatio aspect) {
        if (!hasPermission(player, "mccinema.create")) return;
        create.onExecute(player, name, aspect);
    }

    @Executes
    void createWithDisplayAspect(@Executor Player player,
                                 @Literal({"create", "new", "add"}) String subcommand, String name,
                                 @Literal({"16:9", "4:3", "1:1", "2:1"}) String aspect) {
        if (!hasPermission(player, "mccinema.create")) return;
        create.onExecute(player, name, AspectRatio.fromString(aspect));
    }

    @Executes
    void createWithSize(@Executor Player player, @Literal({"create", "new", "add"}) String subcommand,
                        String name, @CustomArg(AspectRatioArgument.class) AspectRatio aspect,
                        @IntArg(min = 1, max = 64) int width, @IntArg(min = 1, max = 32) int height) {
        if (!hasPermission(player, "mccinema.create")) return;
        create.onExecute(player, name, aspect, width, height);
    }

    @Executes
    void createWithDisplayAspectAndSize(@Executor Player player,
                                        @Literal({"create", "new", "add"}) String subcommand, String name,
                                        @Literal({"16:9", "4:3", "1:1", "2:1"}) String aspect,
                                        @IntArg(min = 1, max = 64) int width,
                                        @IntArg(min = 1, max = 32) int height) {
        if (!hasPermission(player, "mccinema.create")) return;
        create.onExecute(player, name, AspectRatio.fromString(aspect), width, height);
    }

    @Executes
    void delete(CommandSender sender, @Literal({"delete", "remove", "rm"}) String subcommand,
                @CustomArg(ScreenArgument.class) Screen screen) {
        if (!hasPermission(sender, "mccinema.delete")) return;
        delete.onExecute(sender, screen);
    }

    @Executes
    void list(CommandSender sender, @Literal({"list", "ls", "screens"}) String subcommand) {
        if (!hasPermission(sender, "mccinema.list")) return;
        list.listScreens(sender);
    }

    @Executes
    void listScreensExplicit(CommandSender sender, @Literal({"list", "ls"}) String subcommand,
                             @Literal("screens") String type) {
        if (!hasPermission(sender, "mccinema.list")) return;
        list.listScreens(sender);
    }

    @Executes
    void listVideos(CommandSender sender, @Literal({"list", "ls", "screens"}) String subcommand,
                    @Literal({"videos", "files"}) String type) {
        if (!hasPermission(sender, "mccinema.list")) return;
        list.listVideos(sender);
    }

    @Executes
    void info(CommandSender sender, @Literal({"info", "status", "stats"}) String subcommand,
              @CustomArg(ScreenArgument.class) Screen screen) {
        if (!hasPermission(sender, "mccinema.info")) return;
        info.onExecute(sender, screen);
    }

    @Executes
    void play(CommandSender sender, @Literal({"play", "start"}) String subcommand,
              @CustomArg(ScreenArgument.class) Screen screen,
              @CustomArg(PlayRequestArgument.class) PlayRequest request) {
        if (!hasPermission(sender, "mccinema.play")) return;
        play.onExecute(screen, request, sender);
    }

    @Executes
    void pause(CommandSender sender, @Literal("pause") String subcommand,
               @CustomArg(ScreenArgument.class) Screen screen) {
        if (!hasPermission(sender, "mccinema.control")) return;
        pause.onExecute(sender, screen);
    }

    @Executes
    void resume(CommandSender sender, @Literal({"resume", "unpause"}) String subcommand,
                @CustomArg(ScreenArgument.class) Screen screen) {
        if (!hasPermission(sender, "mccinema.control")) return;
        resume.onExecute(sender, screen);
    }

    @Executes
    void stop(CommandSender sender, @Literal("stop") String subcommand,
              @CustomArg(ScreenArgument.class) Screen screen) {
        if (!hasPermission(sender, "mccinema.control")) return;
        stop.onExecute(sender, screen);
    }

    @Executes
    void seek(CommandSender sender, @Literal({"seek", "goto", "jump"}) String subcommand,
              @CustomArg(ScreenArgument.class) Screen screen,
              @CustomArg(SeekTimeArgument.class) Long time) {
        if (!hasPermission(sender, "mccinema.control")) return;
        seek.onExecute(sender, screen, time);
    }

    @Executes
    void crop(@Executor Player player, @Literal({"crop", "zoom", "viewport"}) String subcommand,
              @CustomArg(ScreenArgument.class) Screen screen) {
        if (!hasPermission(player, "mccinema.crop")) return;
        crop.start(player, screen);
    }

    @Executes
    void cropSave(@Executor Player player, @Literal({"crop", "zoom", "viewport"}) String subcommand,
                  @Literal("save") String action) {
        if (!hasPermission(player, "mccinema.crop")) return;
        crop.save(player);
    }

    @Executes
    void cropReset(@Executor Player player, @Literal({"crop", "zoom", "viewport"}) String subcommand,
                   @Literal("reset") String action) {
        if (!hasPermission(player, "mccinema.crop")) return;
        crop.reset(player);
    }

    @Executes
    void cropCancel(@Executor Player player, @Literal({"crop", "zoom", "viewport"}) String subcommand,
                    @Literal("cancel") String action) {
        if (!hasPermission(player, "mccinema.crop")) return;
        crop.cancel(player);
    }

    @Executes
    void subtitle(@Executor Player player, @Literal("subtitle") String subcommand,
                  @CustomArg(ScreenArgument.class) Screen screen) {
        if (!hasPermission(player, "mccinema.subtitle")) return;
        subtitle.show(player, screen);
    }

    @Executes
    void subtitleToggle(@Executor Player player, @Literal("subtitle") String subcommand,
                        @CustomArg(ScreenArgument.class) Screen screen,
                        @Literal({"on", "off"}) String action) {
        if (!hasPermission(player, "mccinema.subtitle")) return;
        subtitle.personal(player, screen, action, null);
    }

    @Executes
    void subtitleSelect(@Executor Player player, @Literal("subtitle") String subcommand,
                        @CustomArg(ScreenArgument.class) Screen screen,
                        @Literal("select") String action, @StringArg(GREEDY) String track) {
        if (!hasPermission(player, "mccinema.subtitle")) return;
        subtitle.personal(player, screen, action, track);
    }

    @Executes
    void subtitleGlobalToggle(CommandSender sender, @Literal("subtitle") String subcommand,
                              @CustomArg(ScreenArgument.class) Screen screen,
                              @Literal("global") String scope, @Literal({"on", "off"}) String action) {
        if (!hasPermission(sender, "mccinema.subtitle.admin")) return;
        subtitle.global(sender, screen, action, null);
    }

    @Executes
    void subtitleGlobalSelect(CommandSender sender, @Literal("subtitle") String subcommand,
                              @CustomArg(ScreenArgument.class) Screen screen,
                              @Literal("global") String scope, @Literal("select") String action,
                              @StringArg(GREEDY) String track) {
        if (!hasPermission(sender, "mccinema.subtitle.admin")) return;
        subtitle.global(sender, screen, action, track);
    }

    @Executes
    void download(CommandSender sender, @Literal({"download", "dl"}) String subcommand,
                  @CustomArg(DownloadRequestArgument.class) DownloadRequest request) {
        if (!hasPermission(sender, "mccinema.download")) return;
        download.onExecute(request, sender);
    }

    @Executes
    void media(CommandSender sender, @Literal({"media", "toolchain", "resolver"}) String subcommand) {
        if (!hasPermission(sender, "mccinema.media")) return;
        media.show(sender);
    }

    @Executes
    void mediaRetry(CommandSender sender, @Literal({"media", "toolchain", "resolver"}) String subcommand,
                    @Literal("retry") String action) {
        if (!hasPermission(sender, "mccinema.media")) return;
        media.retry(sender);
    }

    @Executes
    void debug(@Executor Player player, @Literal({"debug", "metrics", "perf"}) String subcommand,
               @CustomArg(ScreenArgument.class) Screen screen) {
        if (!hasPermission(player, "mccinema.debug")) return;
        debug.onExecute(CommandInput.arguments(subcommand, screen.getName()), player);
    }

    @Executes
    void debugSetting(@Executor Player player, @Literal({"debug", "metrics", "perf"}) String subcommand,
                      @CustomArg(ScreenArgument.class) Screen screen,
                      @Literal({"show", "status", "temporal", "temp", "error-threshold", "threshold", "et",
                          "temporal-threshold", "tt", "error-diffusion", "diffusion", "ed", "mode",
                          "dither-mode", "dm", "patch-mode", "patch", "pm", "max-patches", "patch-limit",
                          "mpl", "patch-block-size", "pbs", "min-patch-area", "mpa", "full-update-threshold",
                          "fut"}) String setting) {
        if (!hasPermission(player, "mccinema.debug")) return;
        debug.onExecute(CommandInput.arguments(subcommand, screen.getName(), setting), player);
    }

    @Executes
    void debugValue(@Executor Player player, @Literal({"debug", "metrics", "perf"}) String subcommand,
                    @CustomArg(ScreenArgument.class) Screen screen,
                    @Literal({"temporal", "temp", "error-threshold", "threshold", "et", "temporal-threshold",
                        "tt", "error-diffusion", "diffusion", "ed", "mode", "dither-mode", "dm",
                        "patch-mode", "patch", "pm", "max-patches", "patch-limit", "mpl", "patch-block-size",
                        "pbs", "min-patch-area", "mpa", "full-update-threshold", "fut"}) String setting,
                    @StringArg(GREEDY) String value) {
        if (!hasPermission(player, "mccinema.debug")) return;
        debug.onExecute(CommandInput.arguments(subcommand, screen.getName(), setting, value), player);
    }

    @Executes
    void quality(CommandSender sender, @Literal({"quality", "preset", "q"}) String subcommand,
                 @CustomArg(ScreenArgument.class) Screen screen) {
        if (!hasPermission(sender, "mccinema.debug")) return;
        quality.show(sender, screen);
    }

    @Executes
    void qualityShow(CommandSender sender, @Literal({"quality", "preset", "q"}) String subcommand,
                     @CustomArg(ScreenArgument.class) Screen screen,
                     @Literal({"show", "status"}) String action) {
        if (!hasPermission(sender, "mccinema.debug")) return;
        quality.show(sender, screen);
    }

    @Executes
    void qualityHigh(CommandSender sender, @Literal({"quality", "preset", "q"}) String subcommand,
                     @CustomArg(ScreenArgument.class) Screen screen,
                     @Literal({"high", "quality"}) String preset) {
        if (!hasPermission(sender, "mccinema.debug")) return;
        quality.apply(sender, screen, QualityCommand.QualityPreset.QUALITY);
    }

    @Executes
    void qualityBalanced(CommandSender sender, @Literal({"quality", "preset", "q"}) String subcommand,
                         @CustomArg(ScreenArgument.class) Screen screen,
                         @Literal("balanced") String preset) {
        if (!hasPermission(sender, "mccinema.debug")) return;
        quality.apply(sender, screen, QualityCommand.QualityPreset.BALANCED);
    }

    @Executes
    void qualityPerformance(CommandSender sender, @Literal({"quality", "preset", "q"}) String subcommand,
                            @CustomArg(ScreenArgument.class) Screen screen,
                            @Literal("performance") String preset) {
        if (!hasPermission(sender, "mccinema.debug")) return;
        quality.apply(sender, screen, QualityCommand.QualityPreset.PERFORMANCE);
    }

    @Executes
    void reload(CommandSender sender, @Literal("reload") String subcommand) {
        if (!hasPermission(sender, "mccinema.reload")) return;
        reload.onExecute(sender);
    }

    // Permissions are checked here instead of with @Permission: StrokkCommands puts the permission of the
    // last @Executes method on the shared root node, which locks every subcommand behind that one permission.
    private static boolean hasPermission(CommandSender sender, String permission) {
        if (sender.hasPermission(permission)) {
            return true;
        }
        sender.sendMessage(Component.text("You don't have permission to use this command.", NamedTextColor.RED));
        return false;
    }
}
