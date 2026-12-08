package sh.pcx.packmerger.service;

import sh.pcx.packmerger.config.ServiceSettings;
import sh.pcx.packmerger.pcxapi.ErrorReport;
import sh.pcx.packmerger.pcxapi.PluginInfo;
import sh.pcx.packmerger.pcxapi.ServiceClient;
import sh.pcx.packmerger.pcxapi.ServiceException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.function.Supplier;

/**
 * The admin commands that ask the PCX service: {@code /pm changelog},
 * {@code /pm language download <code>} and {@code /pm report [notes] | confirm}. Each only acts
 * when an admin runs it and only while its switch under {@code service:} is on; otherwise it says
 * which switch is off. Nothing here waits for the network on the caller's thread: requests go
 * through {@code async} and the answer is sent to the admin from the thread that receives it
 * (PackMerger's messages may be sent from any thread). Nothing is sent about the server except
 * the report the same admin prepared, read and confirmed.
 */
public final class ServiceCommands {

    /** Where a command's answer goes: a message key and its placeholders as name, value pairs. */
    @FunctionalInterface
    public interface Reply {
        void send(String key, String... placeholders);
    }

    /** Releases {@code changelog} lists. */
    static final int CHANGELOG_RELEASES = 5;

    private final Supplier<ServiceClient> client;
    private final Supplier<ServiceSettings> settings;
    private final Supplier<String> language;
    private final Path dataFolder;
    private final ErrorReports reports;
    private final Supplier<ErrorReports.Environment> environment;
    private final Executor async;

    /**
     * @param language    the {@code language} setting, to say whether a download needs a config change
     * @param environment what a report says about the server, read when the admin asks for one
     * @param async       runs a task off the server's threads
     */
    public ServiceCommands(Supplier<ServiceClient> client, Supplier<ServiceSettings> settings,
                           Supplier<String> language, Path dataFolder, ErrorReports reports,
                           Supplier<ErrorReports.Environment> environment, Executor async) {
        this.client = client;
        this.settings = settings;
        this.language = language;
        this.dataFolder = dataFolder;
        this.reports = reports;
        this.environment = environment;
        this.async = async;
    }

    // ------------------------------------------------------------------ changelog

    /** The recent releases, from the last answer, or asked for now when there is none yet. */
    public void changelog(Reply reply, String running) {
        if (off(reply, settings.get().changelog(), "changelog")) {
            return;
        }
        ServiceClient service = client.get();
        Optional<PluginInfo> known = service.info();
        if (known.isPresent()) {
            showChangelog(reply, known.get(), running);
            return;
        }
        async.execute(() -> service.fetch().whenComplete((answer, error) -> {
            if (answer == null || answer.isEmpty()) {
                reply.send("service-unreachable", "error", "no answer");
            } else {
                showChangelog(reply, answer.get(), running);
            }
        }));
    }

    private static void showChangelog(Reply reply, PluginInfo info, String running) {
        reply.send("changelog-header", "version", running);
        if (info.changelog().isEmpty()) {
            reply.send("changelog-empty");
            return;
        }
        for (PluginInfo.Release release : info.changelog().subList(0,
                Math.min(CHANGELOG_RELEASES, info.changelog().size()))) {
            reply.send("changelog-release", "version", release.version(),
                    "date", release.date() == null ? "" : release.date());
            for (String note : release.notes()) {
                reply.send("changelog-note", "note", note);
            }
        }
    }

    // ------------------------------------------------------------------ language download

    /** {@code language download <code>}: fetches, checks and saves a translation. */
    public void languageDownload(Reply reply, String typed) {
        if (off(reply, settings.get().languages(), "languages")) {
            return;
        }
        String code = typed.strip().toLowerCase(Locale.ROOT);
        if (code.equals("en")) {
            reply.send("language-english");
            return;
        }
        if (!ServiceClient.LANGUAGE_CODE.matcher(code).matches()) {
            reply.send("language-failed", "code", typed, "error", "not a language code (such as de or pt_br)");
            return;
        }
        reply.send("language-downloading", "code", code);
        ServiceClient service = client.get();
        async.execute(() -> service.translation(code).whenComplete((file, error) -> {
            if (error != null) {
                reply.send("language-failed", "code", code, "error", message(error));
                return;
            }
            LanguageFiles.Saved result;
            try {
                result = LanguageFiles.save(dataFolder, code, file.text());
            } catch (IOException | RuntimeException e) {
                reply.send("language-failed", "code", code, "error", message(e));
                return;
            }
            if (result.unchanged()) {
                reply.send("language-unchanged", "file", result.file());
                return;
            }
            boolean current = code.equals(language.get());
            reply.send(current ? "language-saved-current" : "language-saved", "file", result.file(), "code", code);
            if (result.backup() != null) {
                reply.send("language-backup", "backup", result.backup());
            }
        }));
    }

    // ------------------------------------------------------------------ report

    /**
     * {@code report [notes]}: prepares a report for {@code requester} (a player's UUID or
     * "console") and shows what it holds. Nothing is sent.
     */
    public void report(Reply reply, String requester, String notes) {
        if (off(reply, settings.get().reports(), "reports")) {
            return;
        }
        ErrorReports.Environment server = environment.get();
        async.execute(() -> {
            ErrorReport report;
            try {
                String config = Files.readString(dataFolder.resolve("config.yml"), StandardCharsets.UTF_8);
                report = reports.prepare(requester, server, config, notes);
            } catch (IOException | RuntimeException e) {
                reply.send("report-failed", "error", message(e));
                return;
            }
            reply.send("report-header");
            reply.send("report-summary", "plugin", report.plugin(), "version", report.pluginVersion(),
                    "platform", report.platform(), "minecraft", report.minecraftVersion(),
                    "java", report.javaVersion());
            reply.send("report-error", "error", report.error().lines().findFirst().orElse(""),
                    "lines", String.valueOf(report.error().lines().count()));
            reply.send("report-config", "lines", String.valueOf(report.config().lines().count()));
            if (!report.notes().isEmpty()) {
                reply.send("report-notes", "notes", report.notes());
            }
            reply.send("report-file", "file", "plugins/" + dataFolder.getFileName() + "/" + ErrorReports.PREVIEW_FILE);
            reply.send("report-confirm");
        });
    }

    /** {@code report confirm}: sends the report this {@code requester} prepared. Never retried. */
    public void confirm(Reply reply, String requester) {
        if (off(reply, settings.get().reports(), "reports")) {
            return;
        }
        Optional<ErrorReport> waiting = reports.take(requester);
        if (waiting.isEmpty()) {
            reply.send("report-nothing-pending");
            return;
        }
        reply.send("report-sending");
        ServiceClient service = client.get();
        async.execute(() -> service.report(waiting.get()).whenComplete((done, error) -> {
            if (error == null) {
                reply.send("report-sent", "url", done.url());
            } else if (cause(error) instanceof ServiceException failure
                    && failure.kind() == ServiceException.Kind.RATE_LIMITED) {
                reply.send("report-rate-limited", "seconds", String.valueOf(failure.retryAfterSeconds()));
            } else {
                reply.send("report-failed", "error", message(error));
            }
        }));
    }

    // ------------------------------------------------------------------ helpers

    /** True, after telling the admin, when the switch {@code service.<part>} (or service.enabled) is off. */
    private boolean off(Reply reply, boolean on, String part) {
        if (on) {
            return false;
        }
        reply.send("service-off", "setting", settings.get().enabled() ? "service." + part : "service.enabled");
        return true;
    }

    private static Throwable cause(Throwable error) {
        Throwable cause = error;
        while (cause instanceof CompletionException && cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause;
    }

    private static String message(Throwable error) {
        Throwable cause = cause(error);
        return cause.getMessage() == null ? cause.toString() : cause.getMessage();
    }
}
