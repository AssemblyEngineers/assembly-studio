package org.assemblyengine.studio.workspace.worldchange;

import java.awt.Component;
import java.nio.file.Path;
import java.util.function.Supplier;
import javax.swing.JDialog;
import javax.swing.JTextField;
import org.assemblyengine.studio.cli.ApplyDryRun;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.command.CommandForm;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.jspecify.annotations.Nullable;

public final class ApplyDryRunPanel extends LocalCommandPanel {
  interface Run extends LocalCommandPanel.Run {}

  // The superclass constructor calls addFields, which sets these.
  @SuppressWarnings("NullAway.Init")
  private JTextField configuration, server, plan;

  private boolean noPlans;

  public static JDialog show(
      Component parent,
      Path site,
      @Nullable StudioPreferences preferences,
      LocalCommandRuns owner,
      WorkspaceEngine engines,
      CommandForm.Selection selection) {
    return showDialog(
        parent,
        "Apply dry run",
        withEngine(
            withOwner(
                withSelection(new ApplyDryRunPanel(site, preferences, () -> {}), selection), owner),
            engines));
  }

  ApplyDryRunPanel(Path site, @Nullable StudioPreferences preferences, Runnable closeDialog) {
    this(
        site,
        () -> {
          var fetch = new ApplyDryRun();
          return new Run() {
            public CommandReport run(Invocation invocation) {
              return fetch.run(invocation);
            }

            public void cancel() {
              fetch.cancel();
            }
          };
        },
        closeDialog,
        120_000);
    defaultsPreferences(preferences);
  }

  ApplyDryRunPanel(Path site, Supplier<Run> runs, Runnable closeDialog, int deadlineMillis) {
    super(
        Risk.WORLD_OR_SERVER,
        site,
        runs,
        closeDialog,
        deadlineMillis,
        "applyDryRun",
        "Ask this server what the plan would do.",
        "Check this plan against the server without changing the world. A staged plan checks only its first unapplied stage; a later apply still checks the world again.",
        "Apply dry run",
        "Cancel");
  }

  @Override
  protected void addFields(FormLayout.Form form) {
    configuration = newField("applyDryRunConfiguration");
    server = newField("applyDryRunServer");
    serverFields(form, configuration, server);
    plan = targetField(form, "Plan", "applyDryRunPlan");
  }

  @Override
  protected void applyDefaults(CommandDefaults defaults) {
    serverPickers(defaults);
    noPlans = defaults.plans().ids().isEmpty();
    targetPicker(plan, defaults.plans());
  }

  /// A plan that is not chosen is said plainly, and a site with none to choose says that: the
  /// command cannot be built without one, which would otherwise be reported as unusable inputs.
  @Override
  protected @Nullable String inputProblem() {
    if (plan == null || !plan.getText().isBlank()) return null;
    if (!noPlans) return "Choose a saved plan.";
    return CommandDefaults.noPlanMessage(scope());
  }

  @Override
  protected LocalCommandRuns.Entry submit(java.util.List<Invocation> frozen) {
    var selected = selectedArtifact();
    return submit(frozen, () -> CommandForm.DRY_RUN.recheck(selected));
  }

  @Override
  protected String effect(java.util.List<Invocation> frozen) {
    return "Studio will ask "
        + server.getText()
        + " what applying plan "
        + CommandDefaults.shortId(plan.getText())
        + (scope().world() == null ? "" : " in " + scope().label())
        + " would change. The world is not changed.";
  }

  @Override
  protected boolean asksOnly() {
    return true;
  }

  @Override
  protected Invocation invocation() {
    if (configuration.getText().isBlank())
      throw new IllegalArgumentException("Choose an absolute configuration file path.");
    return ApplyDryRun.invocation(
            executablePath(),
            site(),
            Path.of(configuration.getText()),
            server.getText(),
            plan.getText())
        .inWorld(scope().inspection());
  }
}
