package org.assemblyengine.studio.workspace.command;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.assemblyengine.studio.artifacts.PlanDesignInputs;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.cli.RenderBatch;
import org.assemblyengine.studio.cli.SiteCommandOwnership;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.workspace.site.SiteMemory;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;

/// The command package's test seams, for tests of the window and its panels in other packages. The
/// seams stay package-private in the command package, so main code outside it cannot reach them.
public final class CommandTestHooks {
  private CommandTestHooks() {}

  public static final AssetArchiveStore NO_ARCHIVE_STORE = AssetArchiveStore.NONE;
  public static final String EXAMPLE_DESIGN = CommandFlow.EXAMPLE_DESIGN;
  public static final String NO_CELLS = PlanEvidence.NO_CELLS;
  public static final String NO_ELEMENTS = PlanEvidence.NO_ELEMENTS;
  public static final String CHECK_FAILED = ReceiptEligibility.CHECK_FAILED;
  public static final String CHECK_PREPARED = ReceiptEligibility.CHECK_PREPARED;
  public static final String CHECK_ROLLBACK = ReceiptEligibility.CHECK_ROLLBACK;
  public static final String CHECK_ROLLED_BACK = ReceiptEligibility.CHECK_ROLLED_BACK;
  public static final int ACTIVE_LIMIT = LocalCommandRuns.ACTIVE_LIMIT;
  public static final long TEXT_LIMIT = LocalCommandRuns.TEXT_LIMIT;

  /// A run for the receipt note form, which a test supplies in place of the Engine command.
  public interface NoteRun extends ReceiptNotePanel.Run {}

  /// A design prepared before a command, settled against the plan's manifest afterwards.
  public interface PreparedDesign {
    String settle(Path site, PlanDesignInputs manifest) throws IOException;
  }

  public static CommandDefaults loadDefaults(
      Path site,
      StudioPreferences preferences,
      LanguageContext accepted,
      String selectedPlan,
      String selectedReceipt,
      SiteState state)
      throws IOException {
    return CommandDefaults.load(site, preferences, accepted, selectedPlan, selectedReceipt, state);
  }

  public static CommandDefaults loadDefaults(
      Path site,
      StudioPreferences preferences,
      LanguageContext accepted,
      SiteState state,
      Set<CommandForm> forms)
      throws IOException {
    return CommandDefaults.load(site, preferences, accepted, state, forms);
  }

  public static CommandDefaults loadDefaults(
      org.assemblyengine.studio.workspace.site.SiteScope scope,
      StudioPreferences preferences,
      LanguageContext accepted,
      SiteState state,
      Set<CommandForm> forms)
      throws IOException {
    return CommandDefaults.load(scope, preferences, accepted, state, forms, true);
  }

  public static CommandDefaults.LocalFiles localFiles(Path site, StudioPreferences preferences) {
    return CommandDefaults.LocalFiles.read(site, preferences);
  }

  public static Map<String, List<String>> planViews(CommandDefaults defaults) {
    return defaults.planDetails().views();
  }

  public static Map<String, ?> planRenders(CommandDefaults defaults) {
    return defaults.planDetails().renders();
  }

  /// The renders saved for a plan, in the order the receipt note form lists them.
  public static List<?> savedRenders(CommandDefaults defaults, String plan) {
    return defaults.planDetails().renders().get(plan);
  }

  /// The site-relative path of a render from {@link #savedRenders}.
  public static String renderPath(Object savedRender) {
    return ((SavedRender) savedRender).path();
  }

  /// The file name of a render from {@link #savedRenders}.
  public static String renderFilename(Object savedRender) {
    return ((SavedRender) savedRender).entry().filename();
  }

  public static Map<String, PlanPickerLabel> planLabels(CommandDefaults defaults) {
    return defaults.planDetails().labels();
  }

  public static ArtifactDate artifactDate(Instant time, String source) {
    return new ArtifactDate(time, source);
  }

  public static Map<String, ArtifactDate> recordedDates(
      Path site,
      SiteState.Planned saved,
      LocalCommandRuns local,
      MutationRuns mutations,
      List<SiteArtifacts.Receipt> catalog) {
    return ArtifactDate.recorded(site, saved, local, mutations, catalog);
  }

  public static boolean designCurrent(CommandFlow.Facts facts, boolean dirty) {
    return CommandFlow.designCurrent(facts, dirty);
  }

  public static CommandFlow.Facts readFacts(
      Path site, List<Path> designs, SiteArtifacts.Snapshot artifacts, SiteState.Planned confirmed)
      throws IOException {
    return CommandFlowFacts.read(site, designs, artifacts, confirmed);
  }

  public static CommandForm.Selection readTarget(
      CommandForm form, CommandTarget target, CommandDefaults available) {
    return form.readTarget(target, available);
  }

  public static CommandFormReads formReads(
      Function<Set<CommandForm>, Callable<CommandDefaults>> snapshot,
      BiConsumer<Throwable, Runnable> failed) {
    return new CommandFormReads(snapshot, failed);
  }

  public static String designFingerprint(Path site) throws IOException {
    return DesignFingerprint.read(site);
  }

  public static String designFingerprint(Path site, List<Path> designs) throws IOException {
    return DesignFingerprint.read(site, designs);
  }

  /// The fingerprint a plan's manifest records for these design files.
  public static String designFingerprint(Path site, List<Path> designs, PlanDesignInputs manifest)
      throws IOException {
    return DesignFingerprint.read(site, DesignFingerprint.source(site, designs), manifest);
  }

  public static PreparedDesign prepareDesign(Path site, SiteState.Planned previous)
      throws IOException {
    return DesignFingerprint.prepare(site, previous, null)::settle;
  }

  public static boolean designPredates(FileTime changed, Instant launch) {
    return DesignFingerprint.predates(changed, launch);
  }

  public static <T extends LocalCommandPanel> T withSelection(
      T panel, CommandForm.Selection selection) {
    return LocalCommandPanel.withSelection(panel, selection);
  }

  public static void attachEngine(LocalCommandPanel panel, WorkspaceEngine shared) {
    panel.attachEngine(shared);
  }

  public static void attachOwner(LocalCommandPanel panel, LocalCommandRuns shared) {
    panel.attachOwner(shared);
  }

  public static void remember(LocalCommandPanel panel, SiteMemory remembered) {
    panel.remember(remembered);
  }

  public static CommandTarget selectedArtifact(LocalCommandPanel panel) {
    return panel.selectedArtifact();
  }

  public static String selectedTarget(LocalCommandPanel panel) {
    return panel.selectedTarget();
  }

  public static ServerInputs serverInputs(LocalCommandPanel panel) {
    return panel.serverInputs();
  }

  public static String inputProblem(LocalCommandPanel panel) {
    return panel.inputProblem();
  }

  public static String fetchFailure(RenderBatch.Result batch, Predicate<String> snapshotInUse) {
    return LocalCommandPanel.fetchFailure(batch, snapshotInUse);
  }

  public static String friendlyResult(
      String operation, LocalCommandRuns.Entry entry, Predicate<String> snapshotInUse) {
    return LocalCommandPanel.friendlyResult(operation, entry, snapshotInUse);
  }

  public static ReceiptNotePanel notePanel(Path site, Runnable closeDialog) {
    return new ReceiptNotePanel(site, closeDialog);
  }

  public static ReceiptNotePanel notePanel(
      Path site, Supplier<? extends NoteRun> runs, Runnable closeDialog) {
    return new ReceiptNotePanel(site, runs::get, closeDialog);
  }

  public static LocalCommandRuns runs(int historyLimit, long textLimit) {
    return new LocalCommandRuns(historyLimit, textLimit);
  }

  public static LocalCommandRuns runs(
      SiteCommandOwnership ownership, int historyLimit, long textLimit) {
    return new LocalCommandRuns(ownership, historyLimit, textLimit);
  }

  public static void subscribeHistory(LocalCommandRuns runs, Runnable listener) {
    runs.subscribeHistory(listener);
  }

  public static void unsubscribeHistory(LocalCommandRuns runs, Runnable listener) {
    runs.unsubscribeHistory(listener);
  }

  public static int historyListenerCount(LocalCommandRuns runs) {
    return runs.historyListenerCount();
  }

  public static LocalCommandRuns.Entry submitReserved(
      LocalCommandRuns runs,
      String operation,
      Invocation invocation,
      LocalCommandPanel.Run command,
      int timeoutMillis,
      Path canonical,
      SiteCommandOwnership.Lease lease,
      Function<CommandReport, CompletionStage<CommandReport>> reconciliation) {
    return runs.submitReserved(
        operation, invocation, command, timeoutMillis, canonical, lease, reconciliation);
  }

  public static LocalCommandRuns.Entry submitBatch(
      LocalCommandRuns runs,
      String operation,
      List<Invocation> invocations,
      LocalCommandRuns.BatchRun batch,
      int timeoutMillis,
      Supplier<String> preflight) {
    return runs.submitBatch(operation, invocations, batch, timeoutMillis, preflight);
  }

  public static boolean background(LocalCommandRuns.Entry entry) {
    return entry.background();
  }

  public static boolean backgrounded(LocalCommandRuns.Entry entry) {
    return entry.backgrounded();
  }

  public static boolean deadlineReached(LocalCommandRuns.Entry entry) {
    return entry.deadlineReached();
  }

  public static boolean reconciling(LocalCommandRuns.Entry entry) {
    return entry.reconciling();
  }

  public static boolean reconciliationBlocked(LocalCommandRuns.Entry entry) {
    return entry.reconciliationBlocked();
  }

  public static String applied(String receipt) {
    return PlanEvidence.applied(receipt);
  }

  public static PlanOutOfDate outOfDate(boolean design, String inputsBrief, String inputsSentence) {
    return PlanOutOfDate.of(design, inputsBrief, inputsSentence);
  }

  public static ServerChoices serverChoicesFromFile(
      Path site, Path configuration, String remembered, String global) {
    return ServerChoices.fromFile(site, configuration, remembered, global);
  }

  public static ServerChoices.Trouble problemKind(ServerChoices choices) {
    return choices.problem().kind();
  }

  public static String problemMessage(ServerChoices choices) {
    return choices.problem().message();
  }

  public static void browser(ServerInputs inputs, FileBrowser replacement) {
    inputs.browser(replacement);
  }

  public static void readDiskOn(ServerInputs inputs, Executor executor) {
    inputs.readDiskOn(executor);
  }

  public static void remember(ServerInputs inputs, boolean keepKnown) {
    inputs.remember(keepKnown);
  }

  public static void remember(
      ServerInputs inputs, Path file, String name, SiteState.ServerFacts now, boolean keepKnown) {
    inputs.remember(file, name, now, keepKnown);
  }

  public static SiteServerChoice serverChoice(
      SiteMemory memory,
      Path site,
      Executor diskReads,
      Executor eventThread,
      BiPredicate<Path, Path> inSite) {
    return new SiteServerChoice(memory, site, diskReads, eventThread, inSite);
  }

  public static void tickDelivery(SiteArtifactReads reads, Consumer<Runnable> delivery) {
    reads.tickDeliveryForTest(delivery);
  }

  public static String snapshotConfirmation(
      SiteArtifacts.Plan plan, SiteState.Planned confirmed, CommandFlow.Inputs used) {
    return SnapshotAge.confirmation(plan, confirmed, used);
  }

  public static String snapshotDigest(String fingerprint) {
    return SnapshotAge.digest(fingerprint);
  }

  public static String planLine(
      CommandFlow.Inputs made,
      StoredInputs.Stored madeFile,
      CommandFlow.Inputs used,
      StoredInputs.Stored usedFile) {
    return SnapshotAge.planLine(made, madeFile, used, usedFile);
  }

  public static String planLine(
      CommandFlow.Inputs made,
      StoredInputs.Stored madeFile,
      CommandFlow.Inputs used,
      StoredInputs.Stored usedFile,
      String current) {
    return SnapshotAge.planLine(made, madeFile, used, usedFile, current);
  }

  public static String label(ArtifactDate date) {
    return date.label();
  }

  public static String refusal(CommandForm form, String id, CommandDefaults available) {
    return form.refusal(id, available);
  }

  public static CommandDefaults select(CommandForm form, String id, CommandDefaults available) {
    return form.select(id, available);
  }

  public static void applySelection(LocalCommandPanel panel, CommandForm.Selection selection) {
    panel.applySelection(selection);
  }

  public static StoredInputs.Stored stored(String digest, String kind, Instant modified) {
    return new StoredInputs.Stored(digest, kind, modified);
  }

  public static Optional<StoredInputs.Stored> newestSnapshot(StoredInputs inputs) {
    return inputs.newestSnapshot();
  }
}
