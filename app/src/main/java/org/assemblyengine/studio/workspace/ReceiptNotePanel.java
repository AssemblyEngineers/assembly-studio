package org.assemblyengine.studio.workspace;

import java.awt.Component;
import java.nio.file.Path;
import java.util.function.Supplier;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JCheckBox;
import javax.swing.JDialog;
import javax.swing.JList;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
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
  private JList<String> available;
  private JCheckBox rollback, rememberBy;
  private CommandDefaults defaults;

  private record ImageVersion(Object key, long size, java.nio.file.attribute.FileTime modified) {}

  private final java.util.Map<String, ImageVersion> seen = new java.util.HashMap<>();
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
            if (value instanceof String path) {
              setText(Path.of(path).getFileName().toString());
              setToolTipText(path);
              getAccessibleContext().setAccessibleDescription(path);
            }
            return this;
          }
        });
    available.addListSelectionListener(event -> {
      if (!event.getValueIsAdjusting()) {
        noteSeen();
        renders.setText(String.join("\n", available.getSelectedValuesList()));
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
    var name = defaults.files().inspector().read();
    if (name.isBlank()) name = System.getProperty("user.name", "");
    if (by.getText().isBlank()) by.setText(name);
    registerControl(
        CommandPickers.editableChoices(
            by, name.isBlank() ? java.util.List.of() : java.util.List.of(name)));
    updateRenders();
  }

  private void updateRenders() {
    if (defaults == null || available == null || renders == null) return;
    var selected = available.getSelectedValuesList();
    var paths =
        defaults.planDetails().renders().getOrDefault(plan.getText(), java.util.List.of()).stream()
            .filter(path -> !rollback.isSelected() || path.endsWith(".before.png"))
            .toList();
    available.setListData(paths.toArray(String[]::new));
    var indices =
        java.util.stream.IntStream.range(0, paths.size())
            .filter(index -> selected.contains(paths.get(index)))
            .toArray();
    if (indices.length > 0) available.setSelectedIndices(indices);
    renders.setText(String.join("\n", available.getSelectedValuesList()));
  }

  private ImageVersion written(String path) {
    try {
      var attributes =
          java.nio.file.Files.readAttributes(
              site().resolve(path),
              java.nio.file.attribute.BasicFileAttributes.class,
              java.nio.file.LinkOption.NOFOLLOW_LINKS);
      return attributes.isRegularFile()
          ? new ImageVersion(attributes.fileKey(), attributes.size(), attributes.lastModifiedTime())
          : null;
    } catch (java.io.IOException | RuntimeException gone) {
      return null;
    }
  }

  private void noteSeen() {
    var selected = available.getSelectedValuesList();
    seen.keySet().retainAll(selected);
    for (var path : selected) if (!seen.containsKey(path)) seen.put(path, written(path));
  }

  /// Takes a render written since it was selected out of the selection, and says which.
  private void dropChangedRenders() {
    var keep = new java.util.ArrayList<Integer>();
    String changed = null;
    for (int index : available.getSelectedIndices()) {
      var path = available.getModel().getElementAt(index);
      var now = written(path);
      if (now != null && now.equals(seen.get(path))) keep.add(index);
      else changed = path;
    }
    if (changed == null) return;
    seen.remove(changed);
    changedRender = Path.of(changed).getFileName().toString();
    available.setSelectedIndices(keep.stream().mapToInt(Integer::intValue).toArray());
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
  protected void prepareSubmission(
      java.util.List<Invocation> frozen,
      java.util.function.BiConsumer<LocalCommandRuns.Entry, PreparationProblem> done) {
    // Run uses the frozen command. Files can change without a new selection event or preview.
    dropChangedRenders();
    if (changedRender != null) {
      done.accept(
          null,
          new PreparationProblem(
              changedRender + " changed after you selected it. Look at it again, then select it.",
              null));
      return;
    }
    super.prepareSubmission(frozen, done);
  }

  @Override
  protected LocalCommandRuns.Entry submit(java.util.List<Invocation> frozen) {
    if (defaults != null && rememberBy.isSelected()) {
      try {
        defaults.files().inspector().save(by.getText());
      } catch (java.io.IOException failure) {
        throw new IllegalArgumentException(
            "Could not remember your name. Turn off Remember my name to continue.");
      }
    }
    var selected = selectedArtifact();
    return submit(frozen, () -> CommandForm.NOTE.recheck(selected));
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
