package org.assemblyengine.studio.workspace.worldchange;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JTextField;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.contracts.ServerConfiguration;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.command.CommandPickers;
import org.assemblyengine.studio.workspace.command.CommandTarget;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.command.ServerInputs;
import org.jspecify.annotations.Nullable;

/// The form before a review: the servers file, the server, the plan or receipt, and the site's
/// choices for them.
///
/// What a person typed is newer than choices the site offered before they typed it. Choices that
/// come while the form cannot take them wait, and when they are taken they are not put over a field
/// edited meanwhile.
final class MutationInputs {
  // An empty list with only "Choose an applied change." gave no reason, and an Apply… button
  // beside it no sense. Roll back undoes a finished Apply, once, so with none left Apply is next.
  static final String NO_RECEIPT =
      "Nothing is left to roll back. Only a completed Apply can be rolled back, and only once."
          + " To change the world again, apply a plan.";

  private final Path site;
  private final MutationReview.Mode mode;
  private final BooleanSupplier canChoose;
  private final Runnable chosen;
  private final JTextField config = new JTextField(),
      server = new JTextField(),
      artifact = new JTextField();
  private final JCheckBox stagedRollback =
      new JCheckBox("Roll back all completed stages of the plan, last stage first");
  private final FormLayout.Form form = FormLayout.form();
  private final Prose artifactHint;
  private final Prose selectedPlanNotice = Prose.small("", "warning-text");
  private final ServerInputs serverInputs;
  private final List<JComponent> pickers = new ArrayList<>();
  // The fields the user has changed since the site's choices were last put in them. Choices that
  // had to wait are not put over these: what a person typed while a review was being prepared is
  // newer than what the site offered before they typed it.
  private final Set<JTextField> edited = new HashSet<>();
  private boolean choosing;
  private @Nullable CommandDefaults defaults;
  private @Nullable CommandDefaults waitingDefaults;

  /// @param canChoose whether the form can take the site's choices now
  /// @param changed told when the person changes an input
  /// @param serverChanged told when the server inputs change their choices or problems
  /// @param chosen told after the site's choices were put in the form
  MutationInputs(
      Path site,
      MutationReview.Mode mode,
      BooleanSupplier canChoose,
      Runnable changed,
      Runnable serverChanged,
      Runnable chosen) {
    this.site = site;
    this.mode = mode;
    this.canChoose = Objects.requireNonNull(canChoose);
    this.chosen = Objects.requireNonNull(chosen);
    // The pickers find a field by its name and its place in the form, so both come first.
    config.setName("mutationConfiguration");
    server.setName("mutationServer");
    artifact.setName("mutationArtifact");
    serverInputs =
        new ServerInputs(
            form,
            site,
            config,
            server,
            picker -> {
              if (!pickers.contains(picker)) pickers.add(picker);
            },
            canChoose,
            serverChanged);
    form.field(
        mode == MutationReview.Mode.APPLY ? "Plan" : "Applied change",
        FormLayout.slot(artifact),
        "");
    // The row added above has a hint line.
    artifactHint = Objects.requireNonNull(form.hintAt(ServerInputs.ROWS, 0));
    artifactHint.setName("mutationArtifactHint");
    if (mode == MutationReview.Mode.APPLY) {
      selectedPlanNotice.setName("mutationSelectedPlanNotice");
      selectedPlanNotice.setVisible(false);
      form.full(selectedPlanNotice);
    } else {
      stagedRollback.setSelected(mode == MutationReview.Mode.ROLLBACK_STAGED);
      stagedRollback.addItemListener(e -> changed.run());
      form.full(stagedRollback);
    }
    form.setName("mutationInputFields");
    observe(changed);
  }

  private void observe(Runnable changed) {
    var changes =
        new DocumentListener() {
          public void insertUpdate(DocumentEvent e) {
            changed(e);
          }

          public void removeUpdate(DocumentEvent e) {
            changed(e);
          }

          public void changedUpdate(DocumentEvent e) {
            changed(e);
          }

          private void changed(DocumentEvent e) {
            if (!choosing)
              for (var field : new JTextField[] {config, server, artifact})
                if (field.getDocument() == e.getDocument()) edited.add(field);
            changed.run();
          }
        };
    for (var field : new JTextField[] {config, server, artifact})
      field.getDocument().addDocumentListener(changes);
    CommandPickers.onTargetVersionChanged(
        artifact,
        () -> {
          if (!choosing) edited.add(artifact);
          changed.run();
        });
  }

  FormLayout.Form form() {
    return form;
  }

  ServerInputs serverInputs() {
    return serverInputs;
  }

  /// Takes the site's choices now, or keeps them until the form can take them.
  ///
  /// @param showingRun whether a submitted command is on show in the form's place
  /// @return whether the choices had to wait
  boolean offer(CommandDefaults choices, boolean showingRun) {
    if (showingRun || !canChoose.getAsBoolean()) {
      waitingDefaults = choices;
      return true;
    }
    waitingDefaults = null;
    edited.clear();
    choose(choices, true, true);
    return false;
  }

  /// Takes the choices that came while the form could not, once it can.
  void takeWaiting(boolean showingRun) {
    var waited = waitingDefaults;
    if (waited == null || showingRun || !canChoose.getAsBoolean()) return;
    waitingDefaults = null;
    boolean servers = !edited.contains(config) && !edited.contains(server);
    boolean artifacts = !edited.contains(artifact);
    if (servers) {
      edited.remove(config);
      edited.remove(server);
    }
    if (artifacts) edited.remove(artifact);
    choose(waited, servers, artifacts);
  }

  /// Puts the site's choices in the form.
  ///
  /// @param servers whether the servers file and server take them
  /// @param artifacts whether the plan or receipt takes them
  private void choose(CommandDefaults choices, boolean servers, boolean artifacts) {
    this.defaults = choices;
    choosing = true;
    try {
      if (servers) serverInputs.show(choices.serverChoices(), choices.scope().world() != null);
      if (artifacts) updateArtifactChoices();
    } finally {
      choosing = false;
    }
    chosen.run();
  }

  private void updateArtifactChoices() {
    if (defaults == null || !canChoose.getAsBoolean()) return;
    boolean apply = mode == MutationReview.Mode.APPLY;
    var options = apply ? defaults.plans() : defaults.receipts().forRollback(artifact.getText());
    var picker = CommandPickers.identities(artifact, options, defaults);
    if (!pickers.contains(picker)) pickers.add(picker);
  }

  /// A review includes the edits already made, so choices that wait may replace later ones only.
  void reviewed() {
    edited.clear();
  }

  void lock(boolean locked) {
    for (var f : new JTextField[] {config, server, artifact}) {
      f.setEnabled(!locked);
      if (f.getClientProperty("commandPicker") == null
          && f.getClientProperty("commandFilePicker") == null) f.setEditable(!locked);
    }
    stagedRollback.setEnabled(!locked);
    pickers.forEach(picker -> picker.setEnabled(!locked));
  }

  /// Fixes the plan or receipt version a selection named.
  void attachTarget(CommandTarget target) {
    CommandPickers.attachTarget(artifact, target);
  }

  boolean hasArtifact() {
    return !artifact.getText().isBlank();
  }

  /// Whether every field has something in it, so the command can be previewed.
  boolean filled() {
    return !config.getText().isBlank()
        && !server.getText().isBlank()
        && !artifact.getText().isBlank();
  }

  /// Picker reads can be behind the region already remembered by another form on this EDT. The
  /// latest picker region still supplies the site's declared bounds when none is remembered.
  SiteState.@Nullable Region region() {
    var state = serverInputs.remembered();
    if (state != null && state.region() != null) return state.region();
    var choices = waitingDefaults == null ? defaults : waitingDefaults;
    return choices == null ? null : choices.regions().current();
  }

  /// What a review is prepared from, as the form holds it now.
  ReviewPreparation.Request request(Engine engine) {
    var configuration = Path.of(config.getText());
    var name = server.getText();
    var target = CommandPickers.currentTarget(site, artifact);
    final MutationReview.Mode selected =
        mode == MutationReview.Mode.APPLY
            ? mode
            : stagedRollback.isSelected()
                ? MutationReview.Mode.ROLLBACK_STAGED
                : MutationReview.Mode.ROLLBACK;
    var remembered = serverInputs.remembered();
    return new ReviewPreparation.Request(selected, engine, configuration, name, target, remembered);
  }

  /// The engine arguments the inputs make, before the review fixes them.
  ///
  /// @throws InvalidPathException when the servers file is not a path
  List<String> previewArguments() {
    var args = new ArrayList<String>();
    args.add("--json");
    args.add(mode == MutationReview.Mode.APPLY ? "apply" : "rollback");
    if (mode != MutationReview.Mode.APPLY && stagedRollback.isSelected()) args.add("--stage");
    args.add(artifact.getText());
    args.add("--servers");
    args.add(Path.of(config.getText()).toString());
    args.add("--server");
    args.add(server.getText());
    return args;
  }

  /// Why the inputs cannot be reviewed, or null.
  @Nullable String problem() {
    try {
      if (!Path.of(config.getText()).isAbsolute())
        return "Choose an absolute path to a servers file.";
    } catch (InvalidPathException invalid) {
      return "Choose a valid servers file.";
    }
    if (!ServerConfiguration.validName(server.getText())) return "Choose a server.";
    return artifactProblem();
  }

  private @Nullable String artifactProblem() {
    boolean apply = mode == MutationReview.Mode.APPLY;
    var text = artifact.getText();
    if (text.isBlank()) {
      return !apply
          ? missingReceipts() ? NO_RECEIPT : "Choose an applied change."
          : noPlans()
              ? CommandDefaults.noPlanMessage(Objects.requireNonNull(defaults).scope())
              : "Choose a saved plan.";
    }
    if (text.matches(apply ? "p-[0-9a-f]{16}" : "r-[0-9]{12}")) return null;
    return apply ? "Enter a full plan ID." : "Enter the full ID of an applied change.";
  }

  /// Whether the site has no plan at all, whichever command this form is for.
  boolean missingPlans() {
    return defaults != null && defaults.plans().ids().isEmpty();
  }

  /// Whether a Roll back form has no receipt left to roll back.
  boolean missingReceipts() {
    return mode != MutationReview.Mode.APPLY
        && defaults != null
        && storeProblem() == null
        && defaults.receipts().rollbackIds().isEmpty();
  }

  /// Why a Roll back form cannot read the site's receipts, or null.
  @Nullable String storeProblem() {
    return mode == MutationReview.Mode.APPLY || defaults == null
        ? null
        : defaults.receipts().rollbackStoreProblem();
  }

  private boolean noPlans() {
    return mode == MutationReview.Mode.APPLY && missingPlans();
  }

  /// Says under the plan or receipt field what is wrong with it.
  ///
  /// @param shownReason the sentence already beside the buttons, or null
  void updateArtifactHint(@Nullable String shownReason) {
    // With no plan or receipt to choose, the line beside the buttons says so, next to the button
    // for the step before. Saying it under the empty field as well would be the same sentence
    // twice.
    // A receipt store Roll back can't use is said here, under the field it leaves empty, and not
    // beside the buttons. It is not the field's fault, so the field keeps its usual outline.
    var store = storeProblem();
    var reason = store != null ? store : noPlans() || missingReceipts() ? null : artifactProblem();
    LocalCommandPanel.inputHint(
        artifactHint,
        artifact,
        reason,
        store == null && reason != null && !artifact.getText().isBlank());
    // The same holds when the field itself is what blocks the review. The field keeps its outline
    // and its description, and the line beside the buttons, set before this, says the sentence.
    if (shownReason != null && shownReason.equals(reason)) artifactHint.setVisible(false);
  }

  /// Shows the plan evidence for the selected plan of an Apply form.
  ///
  /// @return whether the notice changed
  boolean updatePlanNotice(Function<CommandTarget, String> planNotice) {
    if (mode != MutationReview.Mode.APPLY) return false;
    String text =
        artifactProblem() == null
            ? planNotice.apply(CommandPickers.currentTarget(site, artifact))
            : "";
    if (text.equals(selectedPlanNotice.getText())) return false;
    selectedPlanNotice.setText(text);
    selectedPlanNotice.getAccessibleContext().setAccessibleName(text);
    selectedPlanNotice.setVisible(!text.isEmpty());
    return true;
  }
}
