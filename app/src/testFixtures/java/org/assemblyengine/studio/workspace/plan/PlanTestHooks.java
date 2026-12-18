package org.assemblyengine.studio.workspace.plan;

import java.nio.file.Path;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.swing.JButton;
import javax.swing.JComponent;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.workspace.command.CommandFlow;
import org.assemblyengine.studio.workspace.command.FileBrowser;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.command.PlanOutOfDate;
import org.assemblyengine.studio.workspace.preview.SceneAssets;

/// Reaches the plan package's package-private seams from tests in other packages, so the seams stay
/// out of the public surface the window uses. The command forms come back as the
/// [LocalCommandPanel] they are.
public final class PlanTestHooks {
  private PlanTestHooks() {}

  public static final String PLAN_IS_CURRENT = PlanFreshness.PLAN_IS_CURRENT;
  public static final String PLAN_DATES_CURRENT = PlanFreshness.PLAN_DATES_CURRENT;
  public static final String SITE_INPUTS_UNKNOWN = PlanFreshness.SITE_INPUTS_UNKNOWN;
  public static final String PLAN_NEEDS_ENGINE = PlanSource.PLAN_NEEDS_ENGINE;
  public static final String FIX_DESIGN_ERRORS = PlanSource.FIX_DESIGN_ERRORS;
  public static final String CHECK_STOPPED_RETRY = PlanSource.CHECK_STOPPED_RETRY;
  public static final String PLAN_NEEDS_ATTENTION = PlanUse.PLAN_NEEDS_ATTENTION;
  public static final String READING = KnownPlans.READING;
  public static final String CHANGED = PlanOptions.CHANGED;

  /// The plan comparison's action ids.
  public static final String COMPARE_APPLY = PlanComparisonBrowser.APPLY;

  public static final String COMPARE_RENDER = PlanComparisonBrowser.RENDER;
  public static final String COMPARE_SWAP = PlanComparisonBrowser.SWAP;

  /// The plan history's row labels.
  public static final String IN_WORLD = PlanList.IN_WORLD;

  public static final String ROLLED_BACK = PlanList.ROLLED_BACK;
  public static final String ROLLED_BACK_AGAIN = PlanList.ROLLED_BACK_AGAIN;
  public static final String CAN_REAPPLY = PlanList.CAN_REAPPLY;
  public static final String APPLY_AGAIN = PlanList.APPLY_AGAIN;
  public static final String OUT_OF_DATE = PlanList.OUT_OF_DATE;

  // The command forms.

  /// Lets a test's command stand in for the plan form's own.
  public interface GenerationRun extends PlanGenerationPanel.Run {}

  /// Lets a test's command stand in for the receipt check's own.
  public interface CheckRun extends CheckEvidencePanel.Run {}

  public static PlanGenerationPanel planGenerationPanel(Path site, Runnable closeDialog) {
    return new PlanGenerationPanel(site, closeDialog);
  }

  public static PlanGenerationPanel planGenerationPanel(
      Path site, Supplier<? extends GenerationRun> runs, Runnable closeDialog) {
    return new PlanGenerationPanel(site, runs::get, closeDialog);
  }

  public static void reuseDeliveryForTest(PlanGenerationPanel panel, Consumer<Runnable> delivery) {
    panel.reuseDeliveryForTest(delivery);
  }

  public static Class<? extends LocalCommandPanel> checkEvidencePanelClass() {
    return CheckEvidencePanel.class;
  }

  public static LocalCommandPanel checkEvidencePanel(Path site, Runnable closeDialog) {
    return new CheckEvidencePanel(site, closeDialog);
  }

  public static LocalCommandPanel checkEvidencePanel(
      Path site, Supplier<? extends CheckRun> runs, Runnable closeDialog) {
    return new CheckEvidencePanel(site, runs::get, closeDialog);
  }

  public static LocalCommandPanel fetchWorldPanel(
      Path site,
      StudioPreferences preferences,
      Runnable closeDialog,
      Function<List<Invocation>, LocalCommandRuns.BatchRun> batches) {
    return new FetchWorldPanel(site, preferences, closeDialog, batches);
  }

  public static LocalCommandPanel renderAllPanel(Path site, Runnable closeDialog) {
    return new RenderAllPanel(site, closeDialog);
  }

  public static LocalCommandPanel renderAllPanel(
      Path site,
      Runnable closeDialog,
      BiFunction<Path, String, PlanInspection.Result> inspect,
      Function<List<Invocation>, LocalCommandRuns.BatchRun> batches) {
    return new RenderAllPanel(site, closeDialog, inspect, batches);
  }

  public static void shareArchiveChoice(LocalCommandPanel render, SceneAssets choices) {
    ((RenderAllPanel) render).shareArchiveChoice(choices);
  }

  public static void archiveBrowser(LocalCommandPanel render, FileBrowser browser) {
    ((RenderAllPanel) render).archiveBrowser(browser);
  }

  public static List<Invocation> invocations(LocalCommandPanel render) {
    return ((RenderAllPanel) render).invocations();
  }

  // The plan pane.

  public static boolean isReceiptShowing(PlanPane pane) {
    return pane.isReceiptShowing();
  }

  public static boolean readWhole(PlanPane pane, String id) {
    return pane.readWhole(id);
  }

  /// The plan pane's next-step lead, with what a test reads from it.
  public static final class Lead {
    private final PlanLead lead;

    private Lead(PlanLead lead) {
      this.lead = lead;
    }

    public JComponent component() {
      return lead;
    }

    public String sentence() {
      return lead.sentence();
    }

    public String destination() {
      return lead.destination();
    }

    public JButton step() {
      return lead.step();
    }
  }

  public static Lead planLead(PlanPane pane) {
    return new Lead(pane.planLead());
  }

  /// The id of a plan history row; fails like a cast when the element is not a row.
  public static String rowId(Object element) {
    return ((PlanList.Row) element).id();
  }

  /// Whether the element is the plan history row with this id.
  public static boolean isRow(Object element, String id) {
    return element instanceof PlanList.Row row && row.id().equals(id);
  }

  // Plan freshness.

  public static PlanOutOfDate compare(PlanFreshness freshness, String id, boolean dirty) {
    return freshness.compare(id, dirty);
  }

  public static String designNote(PlanFreshness freshness, String id, boolean dirty) {
    return freshness.designNote(id, dirty);
  }

  public static SiteArtifacts.Plan plan(PlanFreshness freshness, String id) {
    return freshness.plan(id);
  }

  public static String currentReason(
      CommandFlow.Inputs made, CommandFlow.Inputs used, boolean trusted) {
    return PlanFreshness.currentReason(made, used, trusted);
  }

  // Other plan text.

  public static String renderSentence(List<Invocation> renders) {
    return FinishedPlans.renderSentence(renders);
  }

  public static String describe(Path site, String from, String to) {
    return PlanCellComparison.describe(site, from, to);
  }
}
