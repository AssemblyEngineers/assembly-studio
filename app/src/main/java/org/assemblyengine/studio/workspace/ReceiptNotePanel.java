package org.assemblyengine.studio.workspace;

import java.awt.Component;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JCheckBox;
import javax.swing.JDialog;
import javax.swing.JList;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.ReceiptNote;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.Ui;

final class ReceiptNotePanel extends LocalCommandPanel {
  interface Run extends LocalCommandPanel.Run {}

  private JTextField plan, by;
  private JTextArea renders;
  private JList<SavedRender> available;
  private JCheckBox rollback, rememberBy;
  private CommandDefaults defaults;

  private String changedRender;

  static JDialog show(
      Component parent,
      Path site,
      LocalCommandRuns owner,
      WorkspaceEngine engines,
      CommandForm.Selection selection) {
    return showDialog(
        parent,
        "Note inspected renders",
        withEngine(
            withOwner(withSelection(new ReceiptNotePanel(site, () -> {}), selection), owner),
            engines));
  }

  ReceiptNotePanel(Path site, Runnable closeDialog) {
    this(
        site,
        () -> {
          var note = new ReceiptNote();
          return new Run() {
            public CommandReport run(Invocation invocation) {
              return note.run(invocation);
            }

            public void cancel() {
              note.cancel();
            }
          };
        },
        closeDialog);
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
        "Select only renders you inspected. This saves your name and the selected paths in a local inspection record. It does not contact a server or change a world.",
        "Note inspected renders",
        "Cancel");
  }

  @Override
  protected void addFields(FormLayout.Form form) {
    plan = targetField(form, "Plan", "receiptNotePlan");
    by = choiceField(form, "By", "receiptNoteBy");
    rollback = new JCheckBox("Note renders for roll back");
    rollback.setName("receiptNoteRollback");
    rollback.addActionListener(event -> updateRenders());
    form.full(rollback);
    registerControl(rollback);
    rememberBy = new JCheckBox("Remember my name", true);
    rememberBy.setName("receiptNoteRememberBy");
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
        refreshSelectedPaths();
      }
    });
    registerControl(available);
    var availableScroll = new JScrollPane(available);
    StudioTheme.bg(availableScroll.getViewport(), "surface-editor");
    availableScroll.setBorder(Ui.line(1, 1, 1, 1));
    form.field("Renders you inspected", availableScroll);
    renders = new JTextArea(3, 1);
    renders.setName("receiptNoteRenders");
    renders.setEditable(false);
    renders.setVisible(false);
    // The command reads the chosen paths from this text; a row that is not shown takes no space.
    form.full(renders);
    registerInput(renders);
    plan.getDocument()
        .addDocumentListener(
            new javax.swing.event.DocumentListener() {
              public void insertUpdate(javax.swing.event.DocumentEvent event) {
                updateRenders();
              }

              public void removeUpdate(javax.swing.event.DocumentEvent event) {
                updateRenders();
              }

              public void changedUpdate(javax.swing.event.DocumentEvent event) {
                updateRenders();
              }
            });
  }

  @Override
  protected void applyDefaults(CommandDefaults defaults) {
    this.defaults = defaults;
    targetPicker(plan, defaults.plans());
    var name = defaults.files().inspectorName();
    if (name.isBlank()) name = System.getProperty("user.name", "");
    if (by.getText().isBlank()) by.setText(name);
    registerControl(
        CommandPickers.editableChoices(
            by, name.isBlank() ? java.util.List.of() : java.util.List.of(name)));
    updateRenders();
  }

  private void updateRenders() {
    if (defaults == null || available == null || renders == null) return;
    var inspected = Set.copyOf(available.getSelectedValuesList());
    var choices =
        defaults.planDetails().renders().getOrDefault(plan.getText(), List.of()).stream()
            .filter(choice -> !rollback.isSelected() || choice.entry().image().equals("before"))
            .toList();
    available.setListData(choices.toArray(SavedRender[]::new));
    // Retain only the inspected versions. A refresh can replace an image under the same path.
    var keep =
        java.util.stream.IntStream.range(0, choices.size())
            .filter(index -> inspected.contains(choices.get(index)))
            .toArray();
    available.setSelectedIndices(keep);
    refreshSelectedPaths();
  }

  private void refreshSelectedPaths() {
    renders.setText(
        available.getSelectedValuesList().stream()
            .map(SavedRender::path)
            .collect(Collectors.joining("\n")));
  }

  private void removeChanged(List<SavedRender> reviewed, List<SavedRender> invalid) {
    if (!reviewed.equals(available.getSelectedValuesList())) return;
    var removed = Set.copyOf(invalid);
    var keep =
        java.util.Arrays.stream(available.getSelectedIndices())
            .filter(index -> !removed.contains(available.getModel().getElementAt(index)))
            .toArray();
    changedRender = invalid.getFirst().entry().filename();
    available.setSelectedIndices(keep);
  }

  @Override
  protected String inputProblem() {
    if (renders == null || plan == null || plan.getText().isBlank()) return null;
    if (renders.getText().isBlank())
      return changedRender != null
          ? changedRender + " changed after you selected it. Look at it again, then select it."
          : "Select at least one render you inspected.";
    changedRender = null;
    return null;
  }

  @Override
  protected LocalCommandRuns.Entry submit(List<Invocation> frozen) {
    var selected = selectedArtifact();
    var reviewed = List.copyOf(available.getSelectedValuesList());
    var inspector =
        defaults != null && rememberBy.isSelected() ? defaults.files().inspector() : null;
    var name = by.getText();
    return submit(
        frozen,
        () -> {
          String reason = CommandForm.NOTE.recheck(selected);
          if (reason != null) return reason;
          var invalid = SavedRender.changed(selected.site(), selected.id(), reviewed);
          if (!invalid.isEmpty()) {
            SwingUtilities.invokeLater(() -> removeChanged(reviewed, invalid));
            return invalid.getFirst().entry().filename()
                + " changed after you selected it. Look at it again, then select it.";
          }
          try {
            if (inspector != null) inspector.save(name);
            return null;
          } catch (IOException | IllegalArgumentException failure) {
            return "Could not remember your name. Turn off Remember my name to continue.";
          }
        });
  }

  @Override
  protected Invocation invocation() {
    if (plan.getText().isBlank())
      throw new IllegalArgumentException("Choose a plan before saving your review.");
    if (renders.getText().isBlank())
      throw new IllegalArgumentException(
          changedRender != null
              ? changedRender + " changed after you selected it. Look at it again, then select it."
              : available.getModel().getSize() == 0
                  ? "No renders are listed for this plan. Render it first."
                  : "Select at least one render you inspected.");
    return ReceiptNote.invocation(
        executablePath(),
        site(),
        plan.getText(),
        by.getText(),
        renders.getText().lines().filter(line -> !line.isBlank()).toList(),
        rollback.isSelected());
  }
}
