package sh.pcx.packmerger.commands;

import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import sh.pcx.packmerger.PackMergerBootstrap;
import sh.pcx.packmerger.config.MessageManager;
import sh.pcx.packmerger.merge.MergeProvenance;
import sh.pcx.packmerger.merge.PackValidator;
import sh.pcx.packmerger.platform.command.CommandInvocation;
import sh.pcx.packmerger.platform.command.CommandNode;
import sh.pcx.packmerger.platform.command.CommandSpec;
import sh.pcx.packmerger.remote.FetchResult;
import sh.pcx.packmerger.remote.RemotePackManager;
import sh.pcx.packmerger.remote.RemoteSpec;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

/**
 * Defines and handles all PackMerger admin commands.
 *
 * <p>The command tree is platform-neutral ({@link CommandNode}): the platform layer turns it
 * into Brigadier on Paper and Folia (registered through the lifecycle API, not
 * {@code plugin.yml}) and into a Bukkit command on Spigot. All commands require the
 * {@code packmerger.admin} permission (default: op).</p>
 *
 * <p>Available subcommands:</p>
 * <ul>
 *   <li>{@code /packmerger reload} — reloads config, re-initializes the upload provider,
 *       and triggers a full merge-upload cycle</li>
 *   <li>{@code /packmerger validate} — runs validation on the current merged pack</li>
 *   <li>{@code /packmerger status} — displays current plugin state (server name, provider,
 *       last merge time, pack URL, hash, size, etc.)</li>
 *   <li>{@code /packmerger apply [player]} — force-sends the pack to a specific player
 *       or all online players, bypassing the cache</li>
 * </ul>
 *
 * <p>The command is also registered with the alias {@code /pm} for convenience.</p>
 *
 * @see PackMerger
 */
public class PackMergerCommand {

    /** Reference to the owning plugin for component access. */
    private final PackMergerBootstrap plugin;

    /** {@code changelog}, {@code language download} and {@code report}: the PCX service commands. */
    private sh.pcx.packmerger.service.ServiceCommands service;

    /**
     * Creates the command handler. {@link #spec()} is the tree to register.
     *
     * @param plugin the owning PackMergerBootstrap plugin
     */
    public PackMergerCommand(PackMergerBootstrap plugin) {
        this.plugin = plugin;
    }

    /** The PCX service commands, made on first use. */
    private synchronized sh.pcx.packmerger.service.ServiceCommands service() {
        if (service == null) {
            service = new sh.pcx.packmerger.service.ServiceCommands(plugin::getService,
                    () -> plugin.getConfigManager().getServiceSettings(), () -> plugin.getConfigManager().getLanguage(),
                    plugin.getDataFolder().toPath(), plugin.getErrorReports(),
                    () -> new sh.pcx.packmerger.service.ErrorReports.Environment(
                            sh.pcx.packmerger.pcxapi.ServiceClient.PLUGIN_ID, plugin.getPlatform().pluginVersion(),
                            plugin.getPlatform().name() + " " + Bukkit.getVersion(), plugin.minecraftVersion(),
                            System.getProperty("java.version", "unknown")),
                    task -> plugin.scheduler().runAsync(task));
        }
        return service;
    }

    /** Sends {@code sender} the answers of a PCX service command. */
    private sh.pcx.packmerger.service.ServiceCommands.Reply replyTo(CommandSender sender) {
        return (key, placeholders) -> plugin.send(sender, plugin.getMessageManager().getMessage(key, placeholders));
    }

    /**
     * Who prepared a report, so only the same sender can confirm it: a player's UUID, "console"
     * for the server console, "rcon" for RCON, a command block's position, or the kind and name
     * of any other sender.
     */
    static String requester(CommandSender sender) {
        if (sender instanceof Player player) {
            return player.getUniqueId().toString();
        }
        if (sender instanceof org.bukkit.command.RemoteConsoleCommandSender) {
            return "rcon";
        }
        if (sender instanceof org.bukkit.command.ConsoleCommandSender) {
            return "console";
        }
        if (sender instanceof org.bukkit.command.BlockCommandSender block) {
            org.bukkit.block.Block at = block.getBlock();
            return "block:" + at.getWorld().getName() + "," + at.getX() + "," + at.getY() + "," + at.getZ();
        }
        return "other:" + sender.getClass().getName() + ":" + sender.getName();
    }

    /**
     * The {@code /packmerger} command tree (alias {@code /pm}).
     *
     * <pre>
     * /packmerger (requires packmerger.admin)
     *   ├── reload    — reload config and re-merge
     *   ├── merge     — re-stage plugin packs, merge and upload (no config reload)
     *   ├── validate  — validate current merged pack
 *   ├── lint [page] — lint the merged pack (page: a page of the last run, if no merge since)
 *   ├── diff [page] — the merged pack against the previous published pack
 *   ├── preview [&lt;player&gt;|confirm|cancel] — a candidate pack for one player, then publish or drop it
     *   ├── status    — show plugin status
     *   ├── verbose [on|off] — show or toggle debug logging (persisted as log-level)
     *   ├── fixup [itemsadder|oraxen|nexo|craftengine|dismiss] — hand pack hosting to PackMerger
     *   ├── apply [player] — force-send pack
     *   ├── inspect [collisions|export|&lt;pack&gt;]
     *   ├── fetch [alias]
     *   ├── profile [list|switch &lt;name&gt;]
     *   ├── priority list|up|down|top|bottom &lt;pack&gt;|set &lt;pack&gt; &lt;position&gt;
     *   ├── changelog — the recent PackMerger releases (PCX service)
     *   ├── language download &lt;code&gt; — a translation of the messages (PCX service)
     *   └── report [notes]|confirm — an error report, shown first, sent on confirm (PCX service)
     * </pre>
     */
    public CommandSpec spec() {
        CommandNode priority = CommandNode.literal("priority")
                .then(CommandNode.literal("list").executes(this::handlePriorityList));
        for (String op : List.of("up", "down", "top", "bottom")) {
            priority.then(CommandNode.literal(op)
                    .then(CommandNode.argument("pack", CommandNode.ArgType.STRING)
                            .executes(ctx -> handlePriorityMove(ctx, op))));
        }
        priority.then(CommandNode.literal("set")
                .then(CommandNode.argument("pack", CommandNode.ArgType.STRING)
                        .then(CommandNode.integer("position", 1).executes(this::handlePrioritySet))));

        CommandNode root = CommandNode.literal("packmerger")
                .then(CommandNode.literal("reload").executes(this::handleReload))
                .then(CommandNode.literal("merge").executes(this::handleMerge))
                .then(CommandNode.literal("validate").executes(this::handleValidate))
                .then(CommandNode.literal("preview")
                        .executes(this::handlePreviewShow)
                        .then(CommandNode.literal("confirm").executes(ctx -> {
                            plugin.confirmPreview(ctx.sender());
                            return 1;
                        }))
                        .then(CommandNode.literal("cancel").executes(ctx -> {
                            plugin.cancelPreview(ctx.sender());
                            return 1;
                        }))
                        .then(CommandNode.argument("player", CommandNode.ArgType.PLAYER)
                                .executes(this::handlePreviewStart)))
                .then(CommandNode.literal("diff")
                        .executes(ctx -> handleDiff(ctx, 0))
                        .then(CommandNode.integer("page", 1).executes(ctx -> handleDiff(ctx, ctx.integer("page")))))
                .then(CommandNode.literal("lint")
                        .executes(ctx -> handleLint(ctx, 0))
                        .then(CommandNode.integer("page", 1).executes(ctx -> handleLint(ctx, ctx.integer("page")))))
                .then(CommandNode.literal("status").executes(this::handleStatus))
                .then(CommandNode.literal("verbose")
                        .executes(this::handleVerboseShow)
                        .then(CommandNode.literal("on").executes(ctx -> handleVerboseSet(ctx, true)))
                        .then(CommandNode.literal("off").executes(ctx -> handleVerboseSet(ctx, false))))
                .then(CommandNode.literal("fixup")
                        .executes(this::handleFixupList)
                        .then(CommandNode.literal("dismiss").executes(this::handleFixupDismiss))
                        .then(CommandNode.literal("itemsadder").executes(ctx -> handleFixup(ctx, "itemsadder")))
                        .then(CommandNode.literal("oraxen").executes(ctx -> handleFixup(ctx, "oraxen")))
                        .then(CommandNode.literal("nexo").executes(ctx -> handleFixup(ctx, "nexo")))
                        .then(CommandNode.literal("craftengine").executes(ctx -> handleFixup(ctx, "craftengine"))))
                .then(CommandNode.literal("apply")
                        .executes(this::handleApplyAll)
                        .then(CommandNode.argument("player", CommandNode.ArgType.PLAYER)
                                .executes(this::handleApplyPlayer)))
                .then(CommandNode.literal("inspect")
                        .executes(this::handleInspectSummary)
                        .then(CommandNode.literal("collisions").executes(this::handleInspectCollisions))
                        .then(CommandNode.literal("export").executes(this::handleInspectExport))
                        .then(CommandNode.argument("pack", CommandNode.ArgType.STRING)
                                .executes(this::handleInspectPack)))
                .then(CommandNode.literal("fetch")
                        .executes(this::handleFetchAll)
                        .then(CommandNode.argument("alias", CommandNode.ArgType.STRING)
                                .executes(this::handleFetchOne)))
                .then(CommandNode.literal("profile")
                        .executes(this::handleProfileList)
                        .then(CommandNode.literal("list").executes(this::handleProfileList))
                        .then(CommandNode.literal("switch")
                                .then(CommandNode.argument("name", CommandNode.ArgType.STRING)
                                        .executes(this::handleProfileSwitch))))
                .then(priority)
                .then(CommandNode.literal("changelog").executes(ctx -> {
                    service().changelog(replyTo(ctx.sender()), plugin.getPlatform().pluginVersion());
                    return 1;
                }))
                .then(CommandNode.literal("language")
                        .then(CommandNode.literal("download")
                                .then(CommandNode.argument("code", CommandNode.ArgType.STRING).executes(ctx -> {
                                    service().languageDownload(replyTo(ctx.sender()), ctx.string("code"));
                                    return 1;
                                }))))
                .then(CommandNode.literal("report")
                        .executes(ctx -> {
                            service().report(replyTo(ctx.sender()), requester(ctx.sender()), "");
                            return 1;
                        })
                        .then(CommandNode.literal("confirm").executes(ctx -> {
                            service().confirm(replyTo(ctx.sender()), requester(ctx.sender()));
                            return 1;
                        }))
                        .then(CommandNode.argument("notes", CommandNode.ArgType.TEXT).executes(ctx -> {
                            service().report(replyTo(ctx.sender()), requester(ctx.sender()), ctx.string("notes"));
                            return 1;
                        })));
        return new CommandSpec(root, List.of("pm"), "packmerger.admin", "PackMerger admin commands",
                () -> plugin.getMessageManager().getMessage("no-permission"));
    }

    /**
     * Handles {@code /packmerger reload} — reloads the config off the main thread, then
     * triggers a full merge-upload cycle. The sender is told when each step finishes.
     *
     * @param ctx the parsed command
     * @return 1 (success)
     */
    private int handleReload(CommandInvocation ctx) {
        CommandSender sender = ctx.sender();
        MessageManager msg = plugin.getMessageManager();
        plugin.send(sender, msg.getMessage("reload.starting"));

        plugin.reloadAsync(sender);

        return 1;
    }

    /**
     * Handles {@code /packmerger merge} — runs the merge + upload pipeline without
     * reloading the config. Plugin packs are re-staged as part of the merge, so
     * this picks up a plugin's freshly rebuilt pack.
     *
     * @param ctx the parsed command
     * @return 1 (success)
     */
    private int handleMerge(CommandInvocation ctx) {
        plugin.mergeAndUpload(ctx.sender());
        return 1;
    }

    /**
     * Handles {@code /packmerger validate} — runs pack validation asynchronously
     * and reports results to the sender.
     *
     * <p>Validation runs on an async thread to avoid blocking the main thread for
     * large packs. Results are dispatched back to the main thread for messaging.</p>
     *
     * @param ctx the parsed command
     * @return 1 if validation started, 0 if no merged pack exists
     */
    private int handleValidate(CommandInvocation ctx) {
        CommandSender sender = ctx.sender();
        MessageManager msg = plugin.getMessageManager();

        File outputFile = plugin.getOutputFile();
        if (!outputFile.exists()) {
            plugin.send(sender, msg.getMessage("validate.no-pack"));
            return 0;
        }

        plugin.send(sender, msg.getMessage("validate.starting"));

        // Run validation off the main thread so large packs don't block ticks.
        // Adventure's sendMessage is thread-safe, so we can message the sender
        // directly from the async task — no main-thread hop needed.
        plugin.scheduler().runAsync(() -> {
            PackValidator.ValidationResult result = plugin.getValidator().validate(outputFile);
            plugin.send(sender, msg.getMessage("validate.complete",
                    "warnings", String.valueOf(result.warnings()),
                    "errors", String.valueOf(result.errors())));
            if (!result.messages().isEmpty()) {
                for (String line : result.messages()) {
                    if (line.startsWith("ERROR:")) {
                        plugin.send(sender, msg.getMessage("validate.error-line", "message", line));
                    } else {
                        plugin.send(sender, msg.getMessage("validate.warning-line", "message", line));
                    }
                }
            }
        });

        return 1;
    }

    /** The last {@code /pm lint} report's lines, for {@code /pm lint <page>}. */
    private final ReportCache lastLint = new ReportCache();

    /**
     * Handles {@code /pm lint} (runs the linter, page 1) and {@code /pm lint <page>} (a page
     * of the last run; runs it first when there is none). Runs off the main thread; waits for
     * the vanilla asset index when {@code validation.vanilla-assets} is on and it is being built.
     */
    private int handleLint(CommandInvocation ctx, int page) {
        CommandSender sender = ctx.sender();
        MessageManager msg = plugin.getMessageManager();
        File outputFile = plugin.getOutputFile();
        List<String> last = lastLint.get(outputFile);
        if (page > 0 && last != null) {
            sendPage(sender, last, page, "lint", "/pm lint", lintReportFile());
            return 1;
        }
        if (!outputFile.exists()) {
            plugin.send(sender, msg.getMessage("validate.no-pack"));
            return 0;
        }
        plugin.send(sender, msg.getMessage("lint.starting"));
        plugin.scheduler().runAsync(() -> {
            try {
                var pending = plugin.ensureVanillaAssets();
                if (pending != null && !pending.isDone()) {
                    plugin.send(sender, msg.getMessage("lint.waiting-index"));
                    try {
                        pending.get(5, java.util.concurrent.TimeUnit.MINUTES);
                    } catch (Exception e) {
                        // describeVanillaAssets() says what went wrong; lint without the index.
                    }
                }
                sh.pcx.packmerger.merge.PackLinter linter = new sh.pcx.packmerger.merge.PackLinter(
                        plugin.getConfigManager().getLintMaxTextureSize(), plugin.currentVanillaAssets());
                long stamp = outputFile.lastModified();
                sh.pcx.packmerger.merge.PackLinter.Report report = linter.lint(outputFile);
                List<String> lines = report.lines();
                if (outputFile.lastModified() == stamp) lastLint.put(outputFile, lines);
                File reportFile = lintReportFile();
                try {
                    Files.writeString(reportFile.toPath(), String.join(System.lineSeparator(), lines)
                            + System.lineSeparator(), StandardCharsets.UTF_8);
                } catch (Exception e) {
                    plugin.getPluginLogger().warning("Could not write " + reportFile.getName() + ": " + e.getMessage());
                }
                List<String> counts = new java.util.ArrayList<>();
                report.counts().forEach((c, n) -> counts.add(c.id() + " " + n));
                plugin.send(sender, msg.getMessage("lint.summary",
                        "count", String.valueOf(report.findings().size()),
                        "categories", counts.isEmpty() ? "none" : String.join(", ", counts),
                        "index", plugin.describeVanillaAssets()));
                if (!lines.isEmpty()) sendPage(sender, lines, Math.max(1, page), "lint", "/pm lint", reportFile);
            } catch (Exception e) {
                plugin.send(sender, msg.getMessage("lint.failed", "error", String.valueOf(e.getMessage())));
            }
        });
        return 1;
    }

    /** {@code /pm preview <player>}: build a candidate and send it to exactly one player. */
    private int handlePreviewStart(CommandInvocation ctx) {
        CommandSender sender = ctx.sender();
        MessageManager msg = plugin.getMessageManager();
        List<Player> players;
        try {
            players = ctx.players("player");
        } catch (Exception e) {
            plugin.send(sender, msg.getMessage("apply.player-error", "error", String.valueOf(e.getMessage())));
            return 0;
        }
        if (players.size() != 1) {
            plugin.send(sender, msg.getMessage(players.isEmpty() ? "apply.no-match" : "preview.one-player"));
            return 0;
        }
        plugin.startPreview(sender, players.get(0));
        return 1;
    }

    /** {@code /pm preview}: what is pending. */
    private int handlePreviewShow(CommandInvocation ctx) {
        MessageManager msg = plugin.getMessageManager();
        var session = plugin.getPreviewState().current();
        if (session == null) {
            plugin.send(ctx.sender(), msg.getMessage("preview.none"));
            return 1;
        }
        plugin.send(ctx.sender(), msg.getMessage("preview.pending", "player", session.targetName(),
                "sha1", session.sha1Hex().substring(0, 8), "time", clock(session.at()),
                "errors", String.valueOf(session.errors()), "warnings", String.valueOf(session.warnings())));
        return 1;
    }

    /** The last {@code /pm diff} lines, for {@code /pm diff <page>}. */
    private final ReportCache lastDiff = new ReportCache();

    /**
     * Handles {@code /pm diff} and {@code /pm diff <page>}: the current merged pack against
     * the newest published pack with other content (files added, removed and changed, and
     * the size change), in chat and in {@code output/last-diff-report.txt}.
     */
    private int handleDiff(CommandInvocation ctx, int page) {
        CommandSender sender = ctx.sender();
        MessageManager msg = plugin.getMessageManager();
        File outputFile = plugin.getOutputFile();
        List<String> last = lastDiff.get(outputFile);
        if (page > 0 && last != null) {
            sendPage(sender, last, page, "diff", "/pm diff", diffReportFile());
            return 1;
        }
        if (!outputFile.exists()) {
            plugin.send(sender, msg.getMessage("validate.no-pack"));
            return 0;
        }
        plugin.scheduler().runAsync(() -> {
            try {
                long stamp = outputFile.lastModified();
                String sha1 = sh.pcx.packmerger.merge.PackFiles.sha1Hex(outputFile);
                var current = sh.pcx.packmerger.merge.PackManifest.of(outputFile, sha1, java.time.Instant.now());
                var base = plugin.getPublishedManifests().latestOtherThan(sha1);
                if (base == null) {
                    plugin.send(sender, msg.getMessage("diff.no-previous"));
                    return;
                }
                sh.pcx.packmerger.merge.PackDiff diff = sh.pcx.packmerger.merge.PackDiff.of(base, current);
                String live = plugin.getCurrentPackSha1Hex();
                String against = base.sha1Hex().substring(0, 8) + ", published " + clock(base.publishedAt());
                String what = sha1.equalsIgnoreCase(live == null ? "" : live) ? "the live pack" : "the merged pack (not published)";
                List<String> lines = new java.util.ArrayList<>();
                lines.add("diff of " + what + " " + sha1.substring(0, 8) + " against " + against);
                lines.add(diff.summary());
                lines.addAll(diff.lines());
                List<String> body = diff.lines();
                if (outputFile.lastModified() == stamp) lastDiff.put(outputFile, body);
                File reportFile = diffReportFile();
                try {
                    Files.writeString(reportFile.toPath(), String.join(System.lineSeparator(), lines)
                            + System.lineSeparator(), StandardCharsets.UTF_8);
                } catch (Exception e) {
                    plugin.getPluginLogger().warning("Could not write " + reportFile.getName() + ": " + e.getMessage());
                }
                plugin.send(sender, msg.getMessage("diff.summary", "what", what, "against", against,
                        "summary", diff.summary()));
                if (!body.isEmpty()) sendPage(sender, body, Math.max(1, page), "diff", "/pm diff", reportFile);
            } catch (Exception e) {
                plugin.send(sender, msg.getMessage("diff.failed", "error", String.valueOf(e.getMessage())));
            }
        });
        return 1;
    }

    private File diffReportFile() {
        return new File(plugin.getOutputFolder(), "last-diff-report.txt");
    }

    private File lintReportFile() {
        return new File(plugin.getOutputFolder(), "lint-report.txt");
    }

    /** Sends one page of report lines with a footer naming the page command and the report file. */
    private void sendPage(CommandSender sender, List<String> lines, int page, String kind, String command, File file) {
        MessageManager msg = plugin.getMessageManager();
        int p = Paginator.clamp(page, lines.size());
        for (String line : Paginator.page(lines, p)) {
            plugin.send(sender, msg.getMessage(kind + ".line", "line", line));
        }
        int pages = Paginator.pages(lines.size());
        plugin.send(sender, msg.getMessage(p < pages ? "report.footer" : "report.footer-last",
                "page", String.valueOf(p), "pages", String.valueOf(pages), "next", String.valueOf(p + 1),
                "command", command, "file", file.getName()));
    }

    /**
     * Handles {@code /packmerger status} — displays comprehensive plugin state information.
     *
     * @param ctx the parsed command
     * @return 1 (success)
     */
    private int handleStatus(CommandInvocation ctx) {
        CommandSender sender = ctx.sender();
        MessageManager msg = plugin.getMessageManager();

        plugin.send(sender, msg.getMessage("status.header"));
        plugin.send(sender, msg.getMessage("status.server",
                "server", plugin.getConfigManager().getServerName()));
        plugin.send(sender, msg.getMessage("status.upload-provider",
                "provider", plugin.getConfigManager().getUploadProvider()));
        plugin.send(sender, msg.getMessage("status.last-merge",
                "time", plugin.getFormattedLastMergeTime()));

        String url = plugin.getCurrentPackUrl();
        plugin.send(sender, msg.getMessage("status.pack-url",
                "url", url != null ? url : "N/A"));
        sendHostingStatus(sender, msg);
        var attempt = plugin.getLastUploadAttempt();
        if (attempt == null) {
            plugin.send(sender, msg.getMessage("status.last-upload-none"));
        } else {
            plugin.send(sender, msg.getMessage(attempt.ok() ? "status.last-upload-ok" : "status.last-upload-failed",
                    "time", clock(attempt.at()), "detail", attempt.detail()));
        }

        String hash = plugin.getCurrentPackHashHex();
        plugin.send(sender, msg.getMessage("status.sha1",
                "hash", hash != null ? hash : "N/A"));

        // Display the output file size if it exists
        File outputFile = plugin.getOutputFile();
        if (outputFile.exists()) {
            long size = outputFile.length();
            String sizeStr;
            if (size < 1024) sizeStr = size + " B";
            else if (size < 1024 * 1024) sizeStr = String.format("%.1f KB", size / 1024.0);
            else sizeStr = String.format("%.1f MB", size / (1024.0 * 1024));
            plugin.send(sender, msg.getMessage("status.pack-size",
                    "size", sizeStr));
        }

        plugin.send(sender, msg.getMessage("status.merging",
                "status", plugin.isMerging() ? "Yes" : "No"));

        // Count and display the number of packs in the packs folder
        File packsFolder = plugin.getPacksFolder();
        File[] packs = packsFolder.listFiles();
        if (packs != null) {
            int count = 0;
            for (File f : packs) {
                // Skip override files and hidden files
                if (f.getName().equals("pack.mcmeta") || f.getName().equals("pack.png")) continue;
                if (f.getName().startsWith(".")) continue;
                if (f.isDirectory() || f.getName().endsWith(".zip")) count++;
            }
            plugin.send(sender, msg.getMessage("status.packs-in-folder",
                    "count", String.valueOf(count)));
        }

        if (plugin.getPluginPackManager() != null && plugin.getConfigManager().isPluginPacksEnabled()) {
            List<String> merged = plugin.getPluginPackManager().getMergedAliases();
            plugin.send(sender, msg.getMessage("status.plugin-packs",
                    "packs", merged.isEmpty() ? "none" : String.join(", ", merged)));
            for (String state : plugin.getPluginPackManager().getIntegrationStates()) {
                plugin.send(sender, msg.getMessage("status.integration", "state", state));
            }
        } else {
            plugin.send(sender, msg.getMessage("status.plugin-packs-off"));
        }
        sendApiPackStatus(sender, msg);
        sendCompetingHostStatus(sender, msg);
        sendBedrockStatus(sender, msg);
        if (plugin.getDistributor() != null) {
            plugin.send(sender, msg.getMessage("status.delivery", "state", plugin.getDistributor().describeDelivery()));
        }
        if (plugin.getProxyLink() != null) {
            plugin.send(sender, msg.getMessage("status.proxy", "state", plugin.getProxyLink().describe()));
        }
        boolean verbose = "debug".equalsIgnoreCase(plugin.getConfigManager().getLogLevel());
        plugin.send(sender, msg.getMessage("status.logging",
                "level", plugin.getConfigManager().getLogLevel(), "verbose", verbose ? "on" : "off"));
        plugin.send(sender, msg.getMessage("status.service",
                "state", plugin.getConfigManager().getServiceSettings().checks() ? "on" : "off"));

        return 1;
    }

    private static String clock(java.time.Instant at) {
        // LocalTime.toString() drops the seconds when they are 00; always print HH:mm:ss.
        return java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss")
                .format(java.time.LocalTime.ofInstant(at, java.time.ZoneId.systemDefault()));
    }

    /** {@code /pm status}: packs registered by other plugins through the API. */
    private void sendApiPackStatus(CommandSender sender, MessageManager msg) {
        var registered = plugin.getRegisteredPacks();
        if (registered.isEmpty()) return;
        List<String> merged = plugin.getApiPackManager().getMergedAliases();
        List<String> parts = new java.util.ArrayList<>();
        for (var r : registered) {
            parts.add(r.alias() + " (" + r.owner() + (merged.contains(r.alias()) ? "" : ", not merged yet") + ")");
        }
        plugin.send(sender, msg.getMessage("status.api-packs", "packs", String.join(", ", parts)));
    }

    /** {@code /pm status}: item plugins that host/send/protect their own pack. */
    private void sendCompetingHostStatus(CommandSender sender, MessageManager msg) {
        sh.pcx.packmerger.integration.CompetingHostManager hosts = plugin.getCompetingHostManager();
        if (hosts == null) return;
        var findings = hosts.getFindings();
        boolean any = false;
        for (var entry : findings.entrySet()) {
            for (var f : entry.getValue()) {
                any = true;
                plugin.send(sender, msg.getMessage(hosts.isDismissed(f) ? "status.host-conflict-dismissed"
                                : "status.host-conflict",
                        "plugin", f.target().pluginName(), "key", f.key(), "value", String.valueOf(f.current()),
                        "fix", String.valueOf(f.fix()), "id", f.target().id()));
            }
        }
        if (!any) {
            plugin.send(sender, msg.getMessage("status.hosts-clean",
                    "checked", findings.isEmpty() ? "none installed" : String.join(", ", findings.keySet())));
        }
    }

    /** {@code /pm status}: Bedrock conversion and Floodgate state. */
    private void sendBedrockStatus(CommandSender sender, MessageManager msg) {
        boolean floodgate = Bukkit.getPluginManager().getPlugin("floodgate") != null;
        boolean geyserApi = java.util.Arrays.stream(Bukkit.getPluginManager().getPlugins())
                .anyMatch(p -> p.getName().startsWith("Geyser-"));
        String detect = floodgate && geyserApi ? "Floodgate and Geyser APIs"
                : floodgate ? "Floodgate API" : geyserApi ? "Geyser API" : "nothing (neither installed)";
        String java = plugin.getConfigManager().isSkipBedrockPlayers() ? "not sent to Bedrock players"
                : "sent to Bedrock players too";
        if (!plugin.getConfigManager().isBedrockEnabled()) {
            plugin.send(sender, msg.getMessage("status.bedrock-off",
                    "floodgate", floodgate ? "installed" : "not installed", "java", java, "detect", detect));
            return;
        }
        var b = plugin.getLastBedrock();
        String last = b == null ? "not run yet"
                : b.items() + " item(s)" + (b.manifestVersion() == null ? "" : ", manifest " + b.manifestVersion())
                + " at " + clock(b.at()) + " (" + b.detail() + ")";
        java.io.File geyser = plugin.resolveGeyserFolder();
        plugin.send(sender, msg.getMessage("status.bedrock-on",
                "last", last,
                "geyser", geyser == null ? "not found" : geyser.getPath() + (geyser.isDirectory() ? "" : " (missing)"),
                "floodgate", floodgate ? "installed" : "not installed", "java", java, "detect", detect));
    }

    // ---- /pm verbose ----------------------------------------------------

    /** {@code /pm verbose} — show whether debug logging is on. */
    private int handleVerboseShow(CommandInvocation ctx) {
        boolean on = "debug".equalsIgnoreCase(plugin.getConfigManager().getLogLevel());
        plugin.send(ctx.sender(), plugin.getMessageManager().getMessage("verbose.state",
                "state", on ? "on" : "off", "level", plugin.getConfigManager().getLogLevel()));
        return 1;
    }

    /** {@code /pm verbose on|off} — set log-level to debug/info and save it to config.yml. */
    private int handleVerboseSet(CommandInvocation ctx, boolean on) {
        CommandSender sender = ctx.sender();
        // Reads and writes config.yml: off the main thread.
        plugin.changeConfigAsync(sender, () -> {
            if (!configWritable(sender)) return;
            plugin.setVerbose(on);
            plugin.send(sender, plugin.getMessageManager().getMessage(
                    on ? "verbose.enabled" : "verbose.disabled"));
            plugin.getPluginLogger().info("Verbose logging " + (on ? "enabled" : "disabled")
                    + " by " + sender.getName() + " (log-level: "
                    + plugin.getConfigManager().getLogLevel() + ")");
        });
        return 1;
    }

    // ---- /pm fixup ------------------------------------------------------

    /** {@code /pm fixup} — list what would be changed. */
    private int handleFixupList(CommandInvocation ctx) {
        CommandSender sender = ctx.sender();
        MessageManager msg = plugin.getMessageManager();
        plugin.scheduler().runAsync(() -> {
            var hosts = plugin.getCompetingHostManager();
            hosts.scan();
            boolean any = false;
            for (var entry : hosts.getFindings().entrySet()) {
                for (var f : entry.getValue()) {
                    any = true;
                    plugin.send(sender, msg.getMessage("fixup.finding", "line", f.describe(), "id", f.target().id()));
                }
            }
            if (!any) plugin.send(sender, msg.getMessage("fixup.none"));
        });
        return 1;
    }

    /** {@code /pm fixup <plugin>} — back up and rewrite the plugin's config. */
    private int handleFixup(CommandInvocation ctx, String id) {
        CommandSender sender = ctx.sender();
        MessageManager msg = plugin.getMessageManager();
        var target = sh.pcx.packmerger.integration.CompetingHosts.target(id);
        if (Bukkit.getPluginManager().getPlugin(target.pluginName()) == null) {
            plugin.send(sender, msg.getMessage("fixup.not-installed", "plugin", target.pluginName()));
            return 0;
        }
        plugin.scheduler().runAsync(() -> {
            try {
                var r = plugin.getCompetingHostManager().fixup(target);
                if (!r.changed()) {
                    plugin.send(sender, msg.getMessage("fixup.nothing", "plugin", target.pluginName(),
                            "detail", r.message()));
                    return;
                }
                plugin.send(sender, msg.getMessage("fixup.done", "plugin", target.pluginName(),
                        "file", target.pluginName() + "/" + target.configFile()));
                r.applied().forEach((k, v) -> plugin.send(sender, msg.getMessage("fixup.change",
                        "key", k, "value", String.valueOf(v))));
                plugin.send(sender, msg.getMessage("fixup.backup", "file", r.backup().getName()));
                plugin.send(sender, msg.getMessage("fixup.next", "reload", target.reloadHint()));
            } catch (Exception e) {
                plugin.send(sender, msg.getMessage("fixup.failed", "plugin", target.pluginName(),
                        "error", String.valueOf(e.getMessage())));
            }
        });
        return 1;
    }

    /** {@code /pm fixup dismiss} — stop warning about the current findings (persisted). */
    private int handleFixupDismiss(CommandInvocation ctx) {
        CommandSender sender = ctx.sender();
        MessageManager msg = plugin.getMessageManager();
        plugin.scheduler().runAsync(() -> {
            try {
                int n = plugin.getCompetingHostManager().dismissAll();
                plugin.send(sender, msg.getMessage("fixup.dismissed", "count", String.valueOf(n)));
            } catch (Exception e) {
                plugin.send(sender, msg.getMessage("fixup.failed", "plugin", "PackMerger",
                        "error", String.valueOf(e.getMessage())));
            }
        });
        return 1;
    }

    /**
     * The hosting part of {@code /pm status}: which provider published the live pack (and
     * why a fallback was used), and for self-host the port, the resolved host with the
     * setting to change when it is not routable, and the last reachability verification.
     */
    private void sendHostingStatus(CommandSender sender, MessageManager msg) {
        sh.pcx.packmerger.upload.UploadChain.Outcome outcome = plugin.getLastUploadOutcome();
        plugin.send(sender, msg.getMessage("status.hosting-route",
                "route", outcome != null ? outcome.describe() : "nothing published yet"));

        sh.pcx.packmerger.upload.SelfHostProvider selfHost = plugin.getSelfHostProvider();
        if (selfHost == null) return;
        plugin.send(sender, msg.getMessage("status.self-host",
                "port", String.valueOf(selfHost.getBoundPort()),
                "state", selfHost.isRunning() ? "listening" : "NOT listening (port could not be bound)"));
        sh.pcx.packmerger.upload.SelfHostAddress.Resolution resolution = selfHost.getResolution();
        if (resolution != null) {
            plugin.send(sender, msg.getMessage("status.resolved-host",
                    "host", resolution.host(), "source", resolution.source().description()));
            if (!resolution.routable()) {
                plugin.send(sender, msg.getMessage("status.host-not-routable", "advice", resolution.advice()));
            }
        }
        sh.pcx.packmerger.upload.SelfHostProvider.Verification v = selfHost.getVerification();
        String time = clock(v.at());
        String key = switch (v.state()) {
            case PASSED -> "status.verification-passed";
            case FAILED -> "status.verification-failed";
            case SKIPPED -> "status.verification-skipped";
            case PENDING -> "status.verification-pending";
        };
        plugin.send(sender, msg.getMessage(key, "detail", v.detail(), "time", time));
    }

    /**
     * Handles {@code /packmerger apply} (no player argument) — force-sends the pack
     * to all online players, bypassing the cache.
     *
     * @param ctx the parsed command
     * @return 1 if the pack was sent, 0 if no merged pack is available
     */
    private int handleApplyAll(CommandInvocation ctx) {
        CommandSender sender = ctx.sender();
        MessageManager msg = plugin.getMessageManager();

        if (plugin.getCurrentPackUrl() == null) {
            plugin.send(sender, msg.getMessage("apply.no-pack"));
            return 0;
        }

        int count = Bukkit.getOnlinePlayers().size();
        plugin.getDistributor().applyToAll();
        plugin.send(sender, msg.getMessage("apply.sent-all",
                "count", String.valueOf(count)));
        return 1;
    }

    /**
     * Handles {@code /packmerger apply <player>} — force-sends the pack to a specific
     * player (or players matching the selector), bypassing the cache.
     *
     * @param ctx the parsed command with a "player" argument
     * @return 1 if the pack was sent, 0 if no pack is available or no player matched
     */
    private int handleApplyPlayer(CommandInvocation ctx) {
        CommandSender sender = ctx.sender();
        MessageManager msg = plugin.getMessageManager();

        if (plugin.getCurrentPackUrl() == null) {
            plugin.send(sender, msg.getMessage("apply.no-pack"));
            return 0;
        }

        try {
            // Resolve the player selector argument (supports @a, @p, player names, etc.)
            List<Player> players = ctx.players("player");

            if (players.isEmpty()) {
                plugin.send(sender, msg.getMessage("apply.no-match"));
                return 0;
            }

            for (Player player : players) {
                plugin.getDistributor().applyPack(player);
                plugin.send(sender, msg.getMessage("apply.sent-player",
                        "player", player.getName()));
            }
        } catch (Exception e) {
            plugin.send(sender, msg.getMessage("apply.player-error",
                    "error", e.getMessage()));
            return 0;
        }

        return 1;
    }

    /** Shared MiniMessage parser for the inspect subcommands' styled output. */
    private static final MiniMessage MINI = MiniMessage.miniMessage();

    /** Sends each rendered line through MiniMessage to the given sender. */
    private void sendAll(CommandSender sender, List<String> lines) {
        for (String line : lines) {
            plugin.send(sender, MINI.deserialize(line));
        }
    }

    /** {@code /pm inspect} — top-line summary of the last merge. */
    private int handleInspectSummary(CommandInvocation ctx) {
        CommandSender sender = ctx.sender();
        MergeProvenance prov = plugin.getLastMergeProvenance();
        sendAll(sender, InspectRenderer.summary(prov));
        return 1;
    }

    /** {@code /pm inspect collisions} — list every path contributed by 2+ packs. */
    private int handleInspectCollisions(CommandInvocation ctx) {
        CommandSender sender = ctx.sender();
        MergeProvenance prov = plugin.getLastMergeProvenance();
        sendAll(sender, InspectRenderer.collisions(prov));
        return 1;
    }

    /** {@code /pm inspect <pack>} — what this pack won + contributed but lost on. */
    private int handleInspectPack(CommandInvocation ctx) {
        CommandSender sender = ctx.sender();
        String packName = ctx.string("pack");
        MergeProvenance prov = plugin.getLastMergeProvenance();
        sendAll(sender, InspectRenderer.packDetail(prov, packName));
        return 1;
    }

    // ---- /pm fetch ------------------------------------------------------

    /** {@code /pm fetch} — refetch every remote pack, ignoring refresh policy. */
    private int handleFetchAll(CommandInvocation ctx) {
        CommandSender sender = ctx.sender();
        RemotePackManager rpm = plugin.getRemotePackManager();
        List<RemoteSpec> specs = plugin.getConfigManager().getRemotePacks();
        if (specs.isEmpty()) {
            plugin.send(sender, plugin.getMessageManager().getMessage("fetch.none"));
            return 1;
        }
        plugin.scheduler().runAsync(() -> {
            List<FetchResult> results = rpm.fetchAll(specs, RemotePackManager.Trigger.MANUAL);
            for (FetchResult r : results) {
                plugin.send(sender, fetchLine(r));
                sendNextScheduled(sender, r.alias());
            }
            plugin.send(sender, plugin.getMessageManager().getMessage("fetch.merging"));
            plugin.mergeAndUpload(sender);
        });
        return 1;
    }

    /** {@code /pm fetch <alias>} — refetch one named remote pack. */
    private int handleFetchOne(CommandInvocation ctx) {
        CommandSender sender = ctx.sender();
        String alias = ctx.string("alias");
        RemoteSpec spec = plugin.getConfigManager().getRemotePacks().stream()
                .filter(s -> s.alias().equals(alias))
                .findFirst()
                .orElse(null);
        if (spec == null) {
            plugin.send(sender, plugin.getMessageManager().getMessage("fetch.unknown-alias", "alias", alias));
            return 0;
        }
        plugin.scheduler().runAsync(() -> {
            FetchResult result = plugin.getRemotePackManager().fetch(spec);
            plugin.send(sender, fetchLine(result));
            sendNextScheduled(sender, alias);
            plugin.send(sender, plugin.getMessageManager().getMessage("fetch.merging-one"));
            plugin.mergeAndUpload(sender);
        });
        return 1;
    }

    /** Adds the next scheduled re-fetch of {@code alias} ({@code remote-packs.<alias>.schedule}), if any. */
    private void sendNextScheduled(CommandSender sender, String alias) {
        java.time.Instant next = plugin.getRemoteSchedule().nextDue(alias);
        if (next == null) return;
        String when = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
                .withZone(java.time.ZoneId.systemDefault()).format(next);
        plugin.send(sender, plugin.getMessageManager().getMessage("fetch.next-check", "time", when));
    }

    private net.kyori.adventure.text.Component fetchLine(FetchResult r) {
        String key = switch (r.status()) {
            case FETCHED -> "fetch.fetched";
            case NOT_MODIFIED -> "fetch.cached";
            case ERROR_USING_CACHE -> "fetch.failed-using-cache";
            case ERROR_NO_CACHE -> "fetch.failed-no-cache";
            case SKIPPED_BY_POLICY -> "fetch.skipped";
        };
        return plugin.getMessageManager().getMessage(key, "alias", r.alias(), "detail", String.valueOf(r.detail()));
    }

    // ---- /pm profile ----------------------------------------------------

    /** {@code /pm profile [list]} — list defined profiles and mark the active one. */
    private int handleProfileList(CommandInvocation ctx) {
        CommandSender sender = ctx.sender();
        var profiles = plugin.getConfigManager().getProfiles();
        if (profiles.isEmpty()) {
            plugin.send(sender, plugin.getMessageManager().getMessage("profile.none"));
            return 1;
        }
        String active = plugin.getConfigManager().getActiveProfile();
        plugin.send(sender, plugin.getMessageManager().getMessage("profile.header"));
        profiles.forEach((name, cfg) -> plugin.send(sender, plugin.getMessageManager().getMessage(
                name.equals(active) ? "profile.line-active" : "profile.line",
                "name", name, "count", String.valueOf(cfg.priority().size()))));
        return 1;
    }

    /**
     * False, with a message, while config.yml is not valid YAML: the commands that save a
     * setting into it would otherwise write the settings in memory over the admin's file.
     */
    private boolean configWritable(CommandSender sender) {
        String problem = plugin.getConfigManager().unreadableProblem();
        if (problem == null) return true;
        plugin.send(sender, plugin.getMessageManager().getMessage("config-unreadable", "error", problem));
        return false;
    }

    /** {@code /pm profile switch <name>} — activate a profile and re-merge. */
    private int handleProfileSwitch(CommandInvocation ctx) {
        CommandSender sender = ctx.sender();
        String name = ctx.string("name");
        var profiles = plugin.getConfigManager().getProfiles();
        if (!profiles.containsKey(name)) {
            plugin.send(sender, plugin.getMessageManager().getMessage("profile.unknown", "name", name));
            plugin.send(sender, plugin.getMessageManager().getMessage("profile.known",
                    "profiles", String.join(", ", profiles.keySet())));
            return 0;
        }
        // Reads and writes config.yml: off the main thread.
        plugin.changeConfigAsync(sender, () -> {
            if (!configWritable(sender)) return;
            plugin.getConfig().set("active-profile", name);
            plugin.saveConfig();
            plugin.getConfigManager().reload();
            plugin.send(sender, plugin.getMessageManager().getMessage("profile.switched", "name", name));
            plugin.send(sender, plugin.getMessageManager().getMessage("profile.merging"));
            plugin.mergeAndUpload(sender);
        });
        return 1;
    }

    // ---- /pm priority ---------------------------------------------------

    /** {@code /pm priority list} — show current priority order with 1-based indices. */
    private int handlePriorityList(CommandInvocation ctx) {
        CommandSender sender = ctx.sender();
        List<String> priority = plugin.getConfigManager().getPriority();
        if (priority.isEmpty()) {
            plugin.send(sender, plugin.getMessageManager().getMessage("priority.empty"));
            return 1;
        }
        plugin.send(sender, plugin.getMessageManager().getMessage("priority.header"));
        for (int i = 0; i < priority.size(); i++) {
            plugin.send(sender, plugin.getMessageManager().getMessage("priority.line",
                    "position", String.valueOf(i + 1), "pack", priority.get(i)));
        }
        return 1;
    }

    /** Shared handler for up/down/top/bottom ops. */
    private int handlePriorityMove(CommandInvocation ctx, String op) {
        CommandSender sender = ctx.sender();
        String pack = ctx.string("pack");
        List<String> current = plugin.getConfigManager().getPriority();

        List<String> updated;
        try {
            updated = switch (op) {
                case "up" -> PriorityMutator.up(current, pack);
                case "down" -> PriorityMutator.down(current, pack);
                case "top" -> PriorityMutator.top(current, pack);
                case "bottom" -> PriorityMutator.bottom(current, pack);
                default -> throw new IllegalStateException("unknown op: " + op);
            };
        } catch (IllegalArgumentException e) {
            plugin.send(sender, plugin.getMessageManager().getMessage("priority.error", "error", e.getMessage()));
            return 0;
        }

        persistPriorityAndReMerge(sender, updated,
                plugin.getMessageManager().getMessage("priority.moved", "pack", pack, "direction", op));
        return 1;
    }

    /** {@code /pm priority set <pack> <position>} — absolute 1-based placement. */
    private int handlePrioritySet(CommandInvocation ctx) {
        CommandSender sender = ctx.sender();
        String pack = ctx.string("pack");
        int position = ctx.integer("position");
        List<String> current = plugin.getConfigManager().getPriority();

        List<String> updated;
        try {
            updated = PriorityMutator.set(current, pack, position);
        } catch (IllegalArgumentException e) {
            plugin.send(sender, plugin.getMessageManager().getMessage("priority.error", "error", e.getMessage()));
            return 0;
        }

        persistPriorityAndReMerge(sender, updated, plugin.getMessageManager().getMessage("priority.set",
                "pack", pack, "position", String.valueOf(position)));
        return 1;
    }

    /**
     * Writes the updated priority list back to {@code config.yml} via Bukkit's
     * config API (into the active profile's list when a profile is active),
     * invalidates the cached ConfigManager state, and triggers a re-merge. Bukkit's
     * YAML writer keeps the file's values and comments, but may change quoting and
     * spacing.
     */
    private void persistPriorityAndReMerge(CommandSender sender, List<String> updated,
                                           net.kyori.adventure.text.Component updatedMessage) {
        // An active profile's priority shadows the root list (that's what getPriority()
        // returned and the mutation was computed from), so write the change there.
        String activeProfile = plugin.getConfigManager().getActiveProfile();
        String key = activeProfile != null ? "profiles." + activeProfile + ".priority" : "priority";
        // Reads and writes config.yml: off the main thread.
        plugin.changeConfigAsync(sender, () -> {
            if (!configWritable(sender)) return;
            plugin.getConfig().set(key, updated);
            plugin.saveConfig();
            plugin.getConfigManager().reload();
            plugin.send(sender, updatedMessage);
            plugin.send(sender, plugin.getMessageManager().getMessage("priority.merging"));
            plugin.mergeAndUpload(sender);
        });
    }

    /** {@code /pm inspect export} — write the full report to output/last-merge-report.txt. */
    private int handleInspectExport(CommandInvocation ctx) {
        CommandSender sender = ctx.sender();
        MergeProvenance prov = plugin.getLastMergeProvenance();
        if (prov == null) {
            plugin.send(sender, plugin.getMessageManager().getMessage("inspect.no-merge"));
            return 0;
        }

        File reportFile = new File(plugin.getOutputFolder(), "last-merge-report.txt");
        // Writes a file: off the main thread.
        plugin.scheduler().runAsync(() -> {
            try {
                List<String> lines = InspectRenderer.fullReport(prov);
                Files.writeString(reportFile.toPath(), String.join(System.lineSeparator(), lines),
                        StandardCharsets.UTF_8);
                plugin.send(sender, plugin.getMessageManager().getMessage("inspect.exported",
                        "file", reportFile.getAbsolutePath()));
            } catch (Exception e) {
                plugin.send(sender, plugin.getMessageManager().getMessage("inspect.export-failed",
                        "error", String.valueOf(e.getMessage())));
            }
        });
        return 1;
    }
}
