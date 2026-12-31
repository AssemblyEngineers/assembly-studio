package org.assemblyengine.studio.workspace.setup;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import javax.swing.Box;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import org.assemblyengine.studio.artifacts.WorldInspection.World;
import org.assemblyengine.studio.cli.EngineOutcome;
import org.assemblyengine.studio.cli.ServerInfo;
import org.assemblyengine.studio.cli.WorldInspect;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.CommandBlock;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.ListRows;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.workspace.command.CommandConfirmation;
import org.assemblyengine.studio.workspace.command.DetailSlot;
import org.assemblyengine.studio.workspace.setup.Journey.ServerRead;
import org.assemblyengine.studio.workspace.setup.ReviewedDestination.Inspection;
import org.jspecify.annotations.Nullable;

/// Ask the server which dimensions it has, with `ae info`, and choose one.
///
/// The command is shown first and runs when the person presses the button, in the Run pane. It
/// sends one request and writes nothing. A server whose sync mod is too old is refused here, before
/// any region is chosen, with what to do about it.
final class DimensionStep implements WizardStep {
  private final Journey journey;
  private final JPanel panel;
  private final CommandBlock command = new CommandBlock("startInfo");
  private final JPanel commandReview =
      WizardStep.page(
          command,
          Prose.small(
              "It asks the server for its dimensions with one request, and writes nothing.",
              "text-secondary"));
  private final JButton run = Buttons.secondary("Run ae info");
  private final JTextArea destination = WizardStep.text("startInfoServer", "text-secondary");
  private final JTextArea summary = WizardStep.text("startInfoSummary", "text-secondary");
  private final JTextArea problem = WizardStep.text("startInfoProblem", "danger-text");
  private final JTextArea tooOld = WizardStep.text("startTooOld", "warning-text");
  private final JPanel problemDetails = DetailSlot.create();
  private final DefaultListModel<ServerInfo.Dimension> dimensions = new DefaultListModel<>();
  private final JList<ServerInfo.Dimension> list = new JList<>(dimensions);
  private @Nullable ServerRead shown;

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
            destination,
            commandReview,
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
    if (journey.destination == null) {
      clearDimensions();
      if (problem.getText().isEmpty()) {
        problem.setText("Review the server again before you list its dimensions.");
      }
    }
    refresh();
  }

  private @Nullable ServerRead review() {
    var engine = journey.engine;
    var target = journey.destination;
    if (engine == null || target == null) return null;
    // A destination exists only for a made site.
    var site = Objects.requireNonNull(journey.siteFolder);
    var invocation = ServerInfo.invocation(engine, site, target.file(), target.name());
    return new ServerRead(invocation, target);
  }

  void refresh() {
    var target = journey.destination;
    shown = review();
    destination.setText(
        target == null
            ? ""
            : "Server "
                + target.name()
                + " on port "
                + target.facts().port()
                + (target.facts().sandbox() ? ", marked as a sandbox." : "."));
    commandReview.setVisible(target != null);
    if (target == null) {
      command.show("", "");
    } else if (shown == null) {
      command.show("Choose an engine first.", "");
    } else {
      var invocation = shown.invocation();
      var exact = CommandConfirmation.commands(List.of(invocation));
      command.show(exact + "\n\nRuns in " + invocation.directory(), exact);
    }
    run.setText(target == null ? "Review server again" : "Run ae info");
    run.setEnabled((target == null || shown != null) && !journey.running());
    list.setEnabled(!journey.running());
  }

  /// A replacement is shown first. Only a second click can run the command against it.
  void run() {
    if (journey.closed() || journey.running()) return;
    var reviewed = shown;
    if (journey.destination == null) {
      reviewAgain();
      return;
    }
    if (reviewed == null) return;
    problem.setText("");
    tooOld.setText("");
    DetailSlot.show(problemDetails, "startInfoDetails", null);
    summary.setText("");
    check(reviewed, () -> runInfo(reviewed));
  }

  private void reviewAgain() {
    // The steps before this one chose the servers file and the server and made the site.
    var file = Objects.requireNonNull(journey.serversPath);
    var name = Objects.requireNonNull(journey.serverName);
    var site = Objects.requireNonNull(journey.siteFolder);
    journey.checkServer(
        () -> ReviewedDestination.inspect(file, name, site),
        current -> {
          switch (current) {
            case Inspection.Found found -> {
              journey.destination = found.destination();
              problem.setText("");
            }
            case Inspection.Problem unavailable ->
                problem.setText(
                    unavailable.message()
                        + " Check the servers file, then review the server again.");
          }
          refresh();
        });
    refresh();
  }

  private void check(ServerRead reviewed, Runnable accept) {
    journey.confirmServer(reviewed, accept, this::serverChanged);
    refresh();
  }

  private void runInfo(ServerRead reviewed) {
    var invocation = reviewed.invocation();
    var folder = journey.siteIdentity;
    // A runner is used once, so each run has its own.
    var info = new ServerInfo();
    var inspect = new WorldInspect();
    boolean existing = journey.existingWorld || journey.world != null;
    var inspected = new java.util.concurrent.atomic.AtomicReference<World>();
    journey.runServer(
        "Server info",
        reviewed,
        () -> {
          inspect.cancel();
          info.cancel();
        },
        listener -> {
          if (!Objects.requireNonNull(folder).matches(invocation.directory()))
            return new EngineOutcome.NotRun<>(StartProblems.SITE_FOLDER_CHANGED);
          if (!existing) return info.run(invocation, listener);
          try {
            var result =
                inspect.read(Objects.requireNonNull(invocation.engine()), invocation.directory());
            if (result instanceof World world
                && world.pending() == null
                && folder.matches(invocation.directory())) {
              inspected.set(world);
              return info.run(invocation.inWorld(world), listener);
            }
            return new EngineOutcome.NotRun<>("Choose a complete world to resume the fetch.");
          } catch (java.io.IOException failure) {
            return new EngineOutcome.NotRun<>(
                "Studio couldn’t inspect the world.", failure.toString());
          }
        },
        completion -> {
          journey.infoWorld = inspected.get();
          finished(completion);
        },
        null);
    refresh();
  }

  private void clearDimensions() {
    journey.info = null;
    journey.dimension = null;
    dimensions.clear();
    summary.setText("");
  }

  private void serverChanged(Inspection.Problem reason) {
    clearDimensions();
    tooOld.setText("");
    problem.setText(reason.message() + " Review the server again to continue.");
    DetailSlot.show(problemDetails, "startInfoDetails", null);
    refresh();
    journey.changed.run();
  }

  private void finished(Journey.CommandResult<ServerInfo.Info> completion) {
    if (completion.serverProblem() != null) {
      serverChanged(completion.serverProblem());
      return;
    }
    finished(completion.acceptedOutcome());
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
    DetailSlot.show(problemDetails, "startInfoDetails", StartProblems.details(outcome));
    refresh();
    journey.changed.run();
  }

  /// The folder the command runs in, for tests.
  @Nullable Path directory() {
    return journey.siteFolder;
  }

  @Override
  public @Nullable String blocker() {
    if (journey.destination == null) return "Review the server again to continue.";
    if (shown == null) return "Choose an engine first.";
    if (journey.running()) return StartFromServer.WAIT_FOR_COMMAND;
    if (journey.info == null) return "Run ae info to list the server’s dimensions.";
    return journey.dimension == null ? "Choose a dimension." : null;
  }

  @Override
  public String nextLabel() {
    return "Use this dimension";
  }

  @Override
  public void next() {
    // The step is ready only with a command shown.
    if (!journey.closed() && ready()) check(Objects.requireNonNull(shown), journey.advance);
  }

  @Override
  public boolean mayGoBack() {
    // The site exists now and is listed, so the choices before this step are made.
    return false;
  }
}
