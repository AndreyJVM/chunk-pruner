package fr.palawi.chunkpruner.client;

import fr.palawi.chunkpruner.core.config.Config;
import fr.palawi.chunkpruner.core.engine.BackgroundRun;
import fr.palawi.chunkpruner.core.engine.Engine;
import fr.palawi.chunkpruner.core.engine.RunMode;
import fr.palawi.chunkpruner.core.engine.ScreenFlow;
import fr.palawi.chunkpruner.core.report.RunReport;
import fr.palawi.chunkpruner.mc.SingleplayerRun;
import java.nio.file.Path;
import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.MultiLineTextWidget;
import net.minecraft.client.gui.screens.BackupConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.worldselection.EditWorldScreen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.storage.LevelStorageSource;

/**
 * E2 (SPEC section 8): the Chunk Pruner screen of the Edit World screen. It shows the settings,
 * runs a dry run, and offers the prune only after a dry run finished here; a prune starts with the
 * vanilla backup prompt. What it offers and says comes from {@link ScreenFlow}; the run happens on
 * its own thread ({@link SingleplayerRun}).
 */
public final class PrunerScreen extends Screen {
    private static final int TEXT_WIDTH = 300;
    private static final int BAR_WIDTH = 300;
    private static final int BAR_HEIGHT = 10;
    // The colour vanilla's Optimize World screen gives the overworld's progress.
    private static final int BAR_COLOR = 0xFF336622;

    private final Screen parent;
    private final LevelStorageSource.LevelStorageAccess access;
    private final ScreenFlow flow = new ScreenFlow();
    private BackgroundRun run;
    private BackgroundRun.State shown;
    private int ticks;
    private int barTop;

    public PrunerScreen(Screen parent, LevelStorageSource.LevelStorageAccess access) {
        super(Texts.of("chunkpruner.screen.title"));
        this.parent = parent;
        this.access = access;
    }

    @Override
    protected void init() {
        int top = 20;
        top = text(this.title, top) + 12;
        top = text(settings(), top) + 16;
        barTop = text(status(), top) + 8;
        boolean running = running();
        int y = this.height - 28;
        int x = this.width / 2 - 154;
        Button dryRun = Button.builder(Texts.of("chunkpruner.screen.dry_run"), b -> begin(RunMode.DRY_RUN))
                .bounds(x, y, 100, 20)
                .build();
        dryRun.active = !running;
        this.addRenderableWidget(dryRun);
        Button prune = Button.builder(Texts.of("chunkpruner.screen.prune"), b -> askForBackup())
                .bounds(x + 104, y, 100, 20)
                .build();
        prune.active = flow.pruneEnabled(running);
        this.addRenderableWidget(prune);
        Button done = Button.builder(CommonComponents.GUI_DONE, b -> this.onClose())
                .bounds(x + 208, y, 100, 20)
                .build();
        done.active = !running;
        this.addRenderableWidget(done);
    }

    /** Adds a centered block of text and returns the y below it. */
    private int text(Component message, int y) {
        MultiLineTextWidget widget = new MultiLineTextWidget(message, this.font)
                .setMaxWidth(TEXT_WIDTH)
                .setCentered(true);
        widget.setX(this.width / 2 - widget.getWidth() / 2);
        widget.setY(y);
        this.addRenderableWidget(widget);
        return y + widget.getHeight();
    }

    private Component settings() {
        try {
            Config config = SingleplayerRun.configForDisplay();
            // With a threshold above 0, chunks played in for less than it are pruned too (K1).
            return Texts.of(
                    config.inhabitedThresholdTicks() == 0
                            ? "chunkpruner.screen.settings"
                            : "chunkpruner.screen.settings_threshold",
                    SingleplayerRun.configFileShown(this.minecraft.gameDirectory.toPath()),
                    config.protectRadiusChunks(),
                    config.protectNeighborRadiusChunks(),
                    Component.translatable(config.backup() ? "options.on" : "options.off"),
                    config.inhabitedThresholdTicks());
        } catch (Exception e) {
            return Texts.of("chunkpruner.screen.bad_settings", BackgroundRun.messageOf(e));
        }
    }

    private Component status() {
        // Read once: the run thread may change the state between two reads.
        BackgroundRun.State state = run == null ? null : run.state();
        ScreenFlow.Status status = flow.status(
                state,
                run == null ? null : run.mode(),
                run == null ? -1 : run.regionsToRewrite(),
                SingleplayerRun.hasUnfinishedRun(world()));
        return switch (status) {
            case READY -> Texts.of("chunkpruner.screen.ready");
            case READY_UNFINISHED -> Texts.of("chunkpruner.screen.ready_unfinished");
            case BACKUP_FAILED -> Texts.of("chunkpruner.screen.backup_failed");
            case DRY_RUN_RUNNING -> Texts.of("chunkpruner.screen.dry_run_running");
            case PRUNE_PREPARING -> Texts.of("chunkpruner.screen.prune_preparing");
            case PRUNE_RUNNING ->
                Texts.of("chunkpruner.screen.prune_running", run.regionsDone(), run.regionsToRewrite());
            case RESUME_PREPARING -> Texts.of("chunkpruner.screen.resume_preparing");
            case RESUME_RUNNING ->
                Texts.of("chunkpruner.screen.resume_running", run.regionsDone(), run.regionsToRewrite());
            case FAILED -> Texts.of("chunkpruner.screen.failed", String.valueOf(run.problem()));
            case FAILED_UNFINISHED ->
                Texts.of("chunkpruner.screen.failed", String.valueOf(run.problem()))
                        .append(" ")
                        .append(Texts.of("chunkpruner.screen.ready_unfinished"));
            case FINISHED -> finishedWithCleanup();
        };
    }

    private Component finishedWithCleanup() {
        Component done = finished(run.result());
        String cleanup = run.cleanupProblem();
        return cleanup == null
                ? done
                : done.copy().append(" ").append(Texts.of("chunkpruner.screen.cleanup_failed", cleanup));
    }

    private Component finished(Engine.RunResult result) {
        if (result.resumed()) {
            // An interrupted run was finished from its journal; its report is the recorded one.
            return Texts.of("chunkpruner.screen.resumed_done", result.summary());
        }
        RunReport report = result.report();
        String removed = String.format(Locale.ROOT, "%,d", report.pruned());
        String size = String.format(
                Locale.ROOT, "%.1f", Math.max(0, report.bytesBefore() - report.bytesAfter()) / 1_000_000.0);
        String kept = String.format(Locale.ROOT, "%,d", report.kept());
        Component done;
        if (run.mode() == RunMode.DRY_RUN) {
            done = Texts.of("chunkpruner.screen.dry_run_done", removed, size, kept);
        } else if (report.backup() == null) {
            done = Texts.of("chunkpruner.screen.prune_done_no_backup", removed, size, kept);
        } else {
            done = Texts.of("chunkpruner.screen.prune_done", removed, size, kept, report.backup());
        }
        // A skipped dimension or an unreadable region changes what the numbers mean.
        return report.warnings().isEmpty()
                ? done
                : done.copy()
                        .append(" ")
                        .append(Texts.of(
                                "chunkpruner.screen.warnings",
                                report.warnings().size(),
                                String.valueOf(result.textReport())));
    }

    private Path world() {
        return access.getLevelPath(LevelResource.ROOT);
    }

    private boolean running() {
        return run != null && run.state() == BackgroundRun.State.RUNNING;
    }

    private void askForBackup() {
        this.minecraft.gui.setScreen(new BackupConfirmScreen(
                () -> this.minecraft.gui.setScreen(this),
                (backup, eraseCache) -> {
                    if (backup) {
                        // 26.3 makes the world backup in the background behind its own waiting
                        // screen, which has no button: this screen comes back once it is done.
                        EditWorldScreen.makeBackupAndShowToast(access)
                                .thenAcceptAsync(
                                        made -> {
                                            // A failed backup stops the prune the player asked to back up first.
                                            boolean prune = flow.backupAnswered(true, made);
                                            this.minecraft.gui.setScreen(this);
                                            if (prune) {
                                                begin(RunMode.PRUNE);
                                            }
                                        },
                                        this.minecraft);
                    } else {
                        flow.backupAnswered(false, false);
                        this.minecraft.gui.setScreen(this);
                        begin(RunMode.PRUNE);
                    }
                },
                Texts.of("chunkpruner.backup.title"),
                backupDescription(),
                // 26.3 lets the confirm button say what it starts; earlier versions say "and Load".
                Texts.of("chunkpruner.backup.confirm"),
                false));
    }

    /** The prompt says whether Chunk Pruner backs up the files it changes, as its settings say. */
    private Component backupDescription() {
        boolean own;
        try {
            own = SingleplayerRun.configForDisplay().backup();
        } catch (Exception e) {
            own = false;
        }
        return Texts.of(own ? "chunkpruner.backup.description" : "chunkpruner.backup.description_no_backup");
    }

    private void begin(RunMode mode) {
        if (running()) {
            return;
        }
        flow.started(SingleplayerRun.hasUnfinishedRun(world()));
        run = SingleplayerRun.start(world(), mode, Minecraft.class.getClassLoader());
        shown = BackgroundRun.State.RUNNING;
        this.rebuildWidgets();
    }

    @Override
    public void tick() {
        super.tick();
        if (run == null) {
            return;
        }
        BackgroundRun.State state = run.state();
        if (state != shown) {
            shown = state;
            if (state != BackgroundRun.State.RUNNING) {
                flow.ended(run);
            }
            this.rebuildWidgets();
        } else if (state == BackgroundRun.State.RUNNING && ++ticks % 20 == 0) {
            this.rebuildWidgets();
        }
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        super.extractRenderState(graphics, mouseX, mouseY, partialTick);
        progressBar(graphics);
    }

    private void progressBar(GuiGraphicsExtractor graphics) {
        if (run == null || !flow.showsProgress(run.state(), run.mode(), run.regionsToRewrite())) {
            return;
        }
        int left = this.width / 2 - BAR_WIDTH / 2;
        int bottom = barTop + BAR_HEIGHT;
        graphics.fill(left - 1, barTop - 1, left + BAR_WIDTH + 1, bottom + 1, 0xFF000000);
        double share = Math.min(1.0, run.regionsDone() / (double) run.regionsToRewrite());
        graphics.fill(left, barTop, left + (int) (BAR_WIDTH * share), bottom, BAR_COLOR);
    }

    @Override
    public boolean shouldCloseOnEsc() {
        return !running();
    }

    @Override
    public void onClose() {
        if (!running()) {
            this.minecraft.gui.setScreen(parent);
        }
    }
}
