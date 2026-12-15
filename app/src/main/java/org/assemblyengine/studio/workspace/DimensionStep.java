package org.assemblyengine.studio.workspace;

import java.nio.file.Path;
import javax.swing.Box;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import org.assemblyengine.studio.cli.EngineOutcome;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.ServerInfo;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.CommandBlock;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.ListRows;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.Ui;

/// Ask the server which dimensions it has, with `ae info`, and choose one.
///
/// The command is shown first and runs when the person presses the button, in the Run pane. It
/// sends one request and writes nothing. A server whose sync mod is too old is refused here, before
/// any region is chosen, with what to do about it.
final class DimensionStep implements WizardStep {
  private final Journey journey;
  private final JPanel panel;
  private final CommandBlock command = new CommandBlock("startInfo");
  private final JButton run = Buttons.secondary("Run ae info");
  private final JTextArea summary = WizardStep.text("startInfoSummary", "text-secondary");
  private final JTextArea problem = WizardStep.text("startInfoProblem", "danger-text");
  private final JTextArea tooOld = WizardStep.text("startTooOld", "warning-text");
  private final JPanel problemDetails = StartProblems.detailSlot();
  private final DefaultListModel<ServerInfo.Dimension> dimensions = new DefaultListModel<>();
  private final JList<ServerInfo.Dimension> list = new JList<>(dimensions);
  private Invocation shown;

  DimensionStep(Journey journey) {
    this.journey = journey;
    run.setName("startRunInfo");
    run.addActionListener(e -> run());
    list.setName("startDimensions");
    list.getAccessibleContext().setAccessibleName("Dimensions of the server");
    list.setVisibleRowCount(5);
    ListRows.install(
        list,
        dimension ->
            new ListRows.Cell(
                dimension.id()
                    + "   lowest block "
                    + dimension.minY()
                    + ", "
                    + dimension.height()
                    + " blocks high",
                null));
    list.addListSelectionListener(e -> {
      if (e.getValueIsAdjusting()) return;
      journey.dimension = list.getSelectedValue();
      journey.changed.run();
    });
    panel =
        WizardStep.page(
            command,
            Prose.small(
                "It asks the server for its dimensions with one request, and writes nothing.",
                "text-secondary"),
            Ui.row(StudioTheme.px("space-8"), run, Box.createHorizontalGlue()),
            problem,
            tooOld,
            problemDetails,
            summary,
            FormLayout.form().full(new JScrollPane(list)));
  }

  @Override
  public String title() {
    return "Choose a dimension";
  }

  @Override
  public String explanation() {
    return "Run ae info to list the dimensions the server has, then choose the one your world is in.";
  }

  @Override
  public JComponent panel() {
    return panel;
  }

  @Override
  public boolean showsRuns() {
    return true;
  }

  @Override
  public void enter() {
    refresh();
  }

  /// The command for the server and site the person chose, or null while there is no Engine to run.
  private Invocation invocation() {
    var engine = journey.engine;
    if (engine == null) return null;
    var servers = journey.serversPath;
    var site = journey.siteFolder;
    return ServerInfo.invocation(engine, site, servers, journey.serverName);
  }

  void refresh() {
    shown = invocation();
    if (shown == null) {
      command.show("Choose an engine to see the command.", "");
    } else {
      var exact = CommandConfirmation.commands(java.util.List.of(shown));
      command.show(exact + "\n\nRuns in " + shown.directory(), exact);
    }
    run.setEnabled(shown != null && !journey.running());
    list.setEnabled(!journey.running());
  }

  /// Runs `ae info`, as the button does.
  void run() {
    var invocation = shown;
    if (invocation == null || journey.closed() || journey.running()) return;
    problem.setText("");
    tooOld.setText("");
    StartProblems.showDetails(problemDetails, "startInfoDetails", null);
    summary.setText("");
    // A runner is used once, so each run has its own.
    var info = new ServerInfo();
    journey.run(
        "Server info",
        invocation,
        info::cancel,
        listener -> info.run(invocation, listener),
        result -> finished(result.acceptedOutcome()),
        null);
    refresh();
  }

  private void finished(EngineOutcome<ServerInfo.Info> outcome) {
    if (outcome instanceof EngineOutcome.Done<ServerInfo.Info> done) {
      journey.info = done.value();
      dimensions.clear();
      done.value().dimensions().forEach(dimensions::addElement);
      summary.setText(
          "Game "
              + done.value().game()
              + ", sync mod "
              + done.value().mod()
              + ", sync protocol "
              + done.value().protocol()
              + ". "
              + dimensions.size()
              + (dimensions.size() == 1 ? " dimension." : " dimensions."));
      if (!dimensions.isEmpty()) {
        int index = 0;
        for (int i = 0; i < dimensions.size(); i++) {
          if (dimensions.get(i).id().equals("minecraft:overworld")) index = i;
        }
        list.setSelectedIndex(index);
      } else {
        problem.setText("The server reports no dimensions, so there is nothing to fetch.");
      }
    } else if (StartProblems.tooOld(outcome)) {
      journey.info = null;
      dimensions.clear();
      tooOld.setText(StartProblems.tooOldText());
    } else {
      journey.info = null;
      dimensions.clear();
      problem.setText(StartProblems.describe(outcome));
    }
    StartProblems.showDetails(problemDetails, "startInfoDetails", StartProblems.details(outcome));
    refresh();
    journey.changed.run();
  }

  /// The folder the command runs in, for tests.
  Path directory() {
    return journey.siteFolder;
  }

  @Override
  public boolean ready() {
    return journey.dimension != null && !journey.running();
  }

  @Override
  public String nextLabel() {
    return "Use this dimension";
  }

  @Override
  public void next() {
    journey.advance.run();
  }

  @Override
  public boolean mayGoBack() {
    // The site exists now and is listed, so the choices before this step are made.
    return false;
  }
}
