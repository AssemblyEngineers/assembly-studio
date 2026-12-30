package org.assemblyengine.studio.workspace.command;

import java.awt.Component;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JCheckBox;
import javax.swing.JDialog;
import javax.swing.JList;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import org.assemblyengine.studio.artifacts.InspectionRecordInspection.Render;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.ReceiptNote;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.jspecify.annotations.Nullable;

public final class ReceiptNotePanel extends LocalCommandPanel {
  interface Run extends LocalCommandPanel.Run {}

  static final String TITLE = "Record inspected renders";
  private static final String NAME_HELP =
      "Use 1 to 64 characters, starting with a lowercase letter (a-z). The rest can be lowercase"
          + " letters, digits, hyphens or underscores. Try fixture-review or site_lead2.";

  private record Review(
      CommandTarget plan,
      String name,
      List<SavedRender> renders,
      boolean rollback,
      @Nullable InspectorStore inspector) {}

  // The superclass constructor calls addFields, which sets these.
  @SuppressWarnings("NullAway.Init")
  private JTextField plan, by;

  @SuppressWarnings("NullAway.Init")
  private Prose byHint;

  @SuppressWarnings("NullAway.Init")
  private JList<SavedRender> available;

  @SuppressWarnings("NullAway.Init")
  private JCheckBox rollback, rememberBy;

  private @Nullable CommandDefaults defaults;
  private @Nullable Review displayedReview;

  private @Nullable String changedRender;

  public static JDialog show(
      Component parent,
      Path site,
      LocalCommandRuns owner,
      WorkspaceEngine engines,
      CommandForm.Selection selection) {
    return showDialog(
        parent,
        TITLE,
        withEngine(
            withOwner(withSelection(new ReceiptNotePanel(site, () -> {}), selection), owner),
            engines));
  }

  ReceiptNotePanel(Path site, Runnable closeDialog) {
    this(site, () -> noteRun(List.of()), closeDialog);
  }

  private static Run noteRun(List<Render> reviewed) {
    var note = new ReceiptNote(reviewed);
    return new Run() {
      public CommandReport run(Invocation invocation) {
        return note.run(invocation);
      }

      public void cancel() {
        note.cancel();
      }
    };
  }

  ReceiptNotePanel(Path site, Supplier<Run> runs, Runnable closeDialog) {
    this(site, runs, closeDialog, 120_000);
  }

  ReceiptNotePanel(Path site, Supplier<Run> runs, Runnable closeDialog, int deadlineMillis) {
    super(
        Risk.ORDINARY,
        site,
        runs,
        closeDialog,
        deadlineMillis,
        "receiptNote",
        "Record which images you inspected for this plan.",
        "Select only renders you inspected. This saves your name and the selected paths in a local"
            + " inspection record. It does not contact a server or change a world.",
        TITLE,
        "Cancel");
  }

  @Override
  protected void addFields(FormLayout.Form form) {
    plan = targetField(form, "Plan", "receiptNotePlan");
    by = choiceField(form, "By", "receiptNoteBy", NAME_HELP);
    byHint = Objects.requireNonNull(form.hintAt(1, 0)); // NAME_HELP, just added.
    byHint.setName("receiptNoteByHint");
    inputHint(byHint, by, NAME_HELP, false);
    rollback = new JCheckBox("Record renders for rollback");
    rollback.setName("receiptNoteRollback");
    rollback.addActionListener(event -> updateRenders());
    form.full(rollback);
    registerControl(rollback);
    rememberBy = new JCheckBox("Remember my name", true);
    rememberBy.setName("receiptNoteRememberBy");
    rememberBy.addItemListener(event -> selectionChanged());
    form.full(rememberBy);
    registerControl(rememberBy);
    available = new JList<>();
    available.setName("receiptNoteAvailableRenders");
    available.getAccessibleContext().setAccessibleName("Renders you inspected");
    available.setVisibleRowCount(3);
    StudioTheme.bg(available, "surface-editor");
    StudioTheme.fg(available, "text-primary");
    available.setFont(StudioTheme.font("code-small"));
    available.setCellRenderer(
        new DefaultListCellRenderer() {
          @Override
          public Component getListCellRendererComponent(
              JList<?> list, Object value, int index, boolean selected, boolean focus) {
            super.getListCellRendererComponent(list, value, index, selected, focus);
            if (value instanceof SavedRender choice) {
              var path = choice.path();
              setText(choice.entry().filename());
              setToolTipText(path);
              getAccessibleContext().setAccessibleDescription(path);
            }
            return this;
          }
        });
    available.addListSelectionListener(event -> {
      if (!event.getValueIsAdjusting()) {
        selectionChanged();
      }
    });
    registerControl(available);
    var availableScroll = new JScrollPane(available);
    StudioTheme.bg(availableScroll.getViewport(), "surface-editor");
    availableScroll.setBorder(Ui.line(1, 1, 1, 1));
    form.field("Renders you inspected", availableScroll);
    plan.getDocument()
        .addDocumentListener(
            new DocumentListener() {
              public void insertUpdate(DocumentEvent event) {
                updateRenders();
              }

              public void removeUpdate(DocumentEvent event) {
                updateRenders();
              }

              public void changedUpdate(DocumentEvent event) {
                updateRenders();
              }
            });
  }

  @Override
  protected void applyDefaults(CommandDefaults defaults) {
    this.defaults = defaults;
    targetPicker(plan, defaults.plans());
    var name = defaults.files().inspectorName();
    if (!ReceiptNote.isInspectorName(name)) name = System.getProperty("user.name", "");
    boolean suggested = ReceiptNote.isInspectorName(name);
    if (suggested && by.getText().isEmpty()) by.setText(name);
    registerControl(CommandPickers.editableChoices(by, suggested ? List.of(name) : List.of()));
    updateRenders();
  }

  private void updateRenders() {
    if (defaults == null) return;
    var inspected = Set.copyOf(available.getSelectedValuesList());
    var choices =
        defaults.planDetails().renders().getOrDefault(plan.getText(), List.of()).stream()
            .filter(choice -> !rollback.isSelected() || choice.entry().image().equals("before"))
            .toList();
    available.setListData(choices.toArray(SavedRender[]::new));
    // Retain only the inspected versions. A refresh can replace an image under the same path.
    var keep =
        IntStream.range(0, choices.size())
            .filter(index -> inspected.contains(choices.get(index)))
            .toArray();
    available.setSelectedIndices(keep);
    selectionChanged();
  }

  private void removeChanged(List<SavedRender> reviewed, List<SavedRender> invalid) {
    if (!reviewed.equals(available.getSelectedValuesList())) return;
    var removed = Set.copyOf(invalid);
    var keep =
        Arrays.stream(available.getSelectedIndices())
            .filter(index -> !removed.contains(available.getModel().getElementAt(index)))
            .toArray();
    changedRender = invalid.getFirst().entry().filename();
    available.setSelectedIndices(keep);
  }

  @Override
  protected @Nullable String inputProblem() {
    var name = by.getText();
    boolean validName = ReceiptNote.isInspectorName(name);
    boolean picked = !available.isSelectionEmpty();
    inputHint(byHint, by, NAME_HELP, !validName && (!name.isEmpty() || picked));
    if (plan.getText().isBlank()) return "Choose a plan before saving your review.";
    if (!picked)
      return changedRender != null
          ? changedMessage(changedRender)
          : "Select at least one render you inspected.";
    changedRender = null;
    return validName ? null : "Enter a valid name in By.";
  }

  @Override
  protected LocalCommandRuns.Entry submit(List<Invocation> frozen) {
    // invocation() has set this for the command being submitted.
    var review = Objects.requireNonNull(displayedReview);
    if (!review.equals(currentReview()))
      return submit(frozen, () -> "The inspection inputs changed. Review the command again.");
    if (review.plan().scope().world() == null) return submit(frozen, () -> recheck(review));
    var reviewed = review.renders().stream().map(SavedRender::reviewed).toList();
    return submit(frozen, () -> recheck(review), () -> noteRun(reviewed));
  }

  private @Nullable String recheck(Review review) {
    var plan = review.plan();
    String reason = CommandForm.NOTE.recheck(plan);
    if (reason != null) return reason;
    var invalid = SavedRender.changed(plan.scope(), plan.id(), review.renders());
    if (!invalid.isEmpty()) {
      SwingUtilities.invokeLater(() -> removeChanged(review.renders(), invalid));
      return changedMessage(invalid.getFirst().entry().filename());
    }
    // Remember the confirmed name only after the plan and selected renders pass the final read.
    try {
      if (review.inspector() != null) review.inspector().save(review.name());
      return null;
    } catch (IOException | IllegalArgumentException failure) {
      return "Studio couldn’t remember your name. Turn off Remember my name to continue.";
    }
  }

  private static String changedMessage(String filename) {
    return filename + " changed after you selected it. Look at it again, then select it.";
  }

  private Review currentReview() {
    var inspector =
        defaults != null && rememberBy.isSelected() ? defaults.files().inspector() : null;
    return new Review(
        selectedArtifact(),
        by.getText(),
        List.copyOf(available.getSelectedValuesList()),
        rollback.isSelected(),
        inspector);
  }

  @Override
  protected @Nullable String effect(List<Invocation> frozen) {
    var review = displayedReview;
    if (review == null) return null;
    return "Studio will record that "
        + review.name()
        + " inspected "
        + counted(review.renders().size(), "render")
        + " of plan "
        + CommandDefaults.shortId(review.plan().id())
        + (scope().world() == null
            ? ". The record is saved in this site."
            : ". Studio saves .ae-world/reviews/"
                + review.plan().id()
                + (review.rollback() ? ".rollback.json" : ".json")
                + " in "
                + scope().label()
                + ".")
        + " No server is contacted.";
  }

  @Override
  protected Invocation invocation() {
    var review = currentReview();
    var invocation =
        ReceiptNote.invocation(
            executablePath(),
            site(),
            review.plan().id(),
            review.name(),
            review.renders().stream().map(SavedRender::path).toList(),
            review.rollback(),
            review.plan().scope().inspection());
    // Keep the inspected versions beside the preview. The paths alone cannot identify the images.
    displayedReview = review;
    return invocation;
  }
}
