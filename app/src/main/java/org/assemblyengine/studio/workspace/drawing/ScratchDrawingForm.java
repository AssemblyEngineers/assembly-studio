package org.assemblyengine.studio.workspace.drawing;

import java.util.Objects;
import java.util.function.Function;
import javax.swing.AbstractButton;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JTextField;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.Prose;
import org.jspecify.annotations.Nullable;

/// The dialog that starts a drawing on a new element: the tool, the element's kind, the design file
/// and the new name. It is current from opening until it is dismissed or retired by the next
/// drawing request. A retired form neither refreshes, starts a drawing nor offers a file to open.
final class ScratchDrawingForm {
  /// What the panel decides about the person's input.
  interface Rules {
    /// Why the chosen tool can't start now, or null.
    @Nullable String toolRefusal(DrawingToolCatalog.Choice choice);

    /// Whether the tool's refusal only waits for something already under way.
    boolean waitingFor(DrawingToolCatalog.Choice choice);

    /// Why a drawing can't start on `element` in `path`, or null.
    @Nullable String startRefusal(String path, String element);

    /// Whether `path` names a closed design file the person can open from here.
    boolean canOpen(String path);
  }

  @FunctionalInterface
  interface Start {
    void start(DrawingToolCatalog.Choice choice, String path, String kind, String element);
  }

  private final DrawingToolCatalog.Result result;
  private final Rules rules;
  private final JComboBox<String> tools;
  private final JComboBox<String> kinds = new JComboBox<>();
  private final JTextField file;
  private final JTextField name = new JTextField();
  private final Prose refusal = Prose.small("", "danger-text");
  private final AbstractButton openFile = Buttons.secondary("Open design file");
  private final DialogScaffold dialog;
  private boolean retired;
  // The design file a refusal offers to open. It expires with the refusal or the form.
  private @Nullable String fileToOpen;

  ScratchDrawingForm(
      DrawingToolCatalog.Result result,
      Function<ToolClient.ToolInfo, String> title,
      String initialFile,
      Rules rules,
      Runnable openDesignFile,
      Start start) {
    this.result = result;
    this.rules = rules;
    var available = result.tools();
    tools = new JComboBox<>(available.stream().map(title).toArray(String[]::new));
    Runnable listKinds =
        () -> {
          kinds.removeAllItems();
          for (String kind : available.get(tools.getSelectedIndex()).kinds()) kinds.addItem(kind);
        };
    tools.addActionListener(event -> {
      listKinds.run();
      refresh();
    });
    listKinds.run();
    file = new JTextField(initialFile);
    refusal.setVisible(false);
    openFile.setActionCommand("tools.open-design-file");
    openFile.putClientProperty("studio.actionId", "tools.open-design-file");
    openFile.addActionListener(event -> openDesignFile.run());
    openFile.setVisible(false);
    tools.getAccessibleContext().setAccessibleName("Authoring tool");
    kinds.getAccessibleContext().setAccessibleName("Element kind");
    file.getAccessibleContext().setAccessibleName("Design file");
    name.getAccessibleContext().setAccessibleName("New element name");
    dialog = new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.ORDINARY);
    dialog.heading("Choose the tool and name the new element.");
    dialog.body(
        FormLayout.form()
            .field("Tool", tools)
            .field("Kind", kinds)
            .field("Design file", file)
            .field("New element name", name)
            .full(refusal)
            .full(openFile));
    dialog.closeLabel("Cancel");
    dialog.onDismiss(this::expire);
    clearRefusalOnFileEdit();
    dialog.primary("Start drawing").addActionListener(event -> submit(start));
  }

  DialogScaffold dialog() {
    return dialog;
  }

  /// Ends the form for a newer drawing request and closes its dialog.
  void retire() {
    expire();
    dialog.dismiss();
  }

  private void expire() {
    retired = true;
    fileToOpen = null;
  }

  /// The closed design file the current refusal offers to open, or null.
  @Nullable String fileToOpen() {
    return fileToOpen;
  }

  /// Rechecks the chosen tool, as when the catalog or a job changes.
  void refresh() {
    if (retired) return;
    var choice = choice();
    var reason = rules.toolRefusal(choice);
    var start = primary();
    if (reason != null || !Buttons.acts(start)) {
      StudioTheme.fg(refusal, rules.waitingFor(choice) ? "text-secondary" : "danger-text");
      showRefusal(reason, null);
    }
    Buttons.block(start, reason);
  }

  /// The constructor adds the primary button before anything can ask for it.
  private JButton primary() {
    return Objects.requireNonNull(dialog.primaryButton());
  }

  private DrawingToolCatalog.Choice choice() {
    return result.choose(result.tools().get(tools.getSelectedIndex()));
  }

  private void submit(Start start) {
    if (retired) return;
    String path = file.getText().strip();
    String element = name.getText().strip();
    var choice = choice();
    if (rules.toolRefusal(choice) != null) {
      refresh();
      return;
    }
    String reason = rules.startRefusal(path, element);
    if (reason != null) {
      showRefusal(reason, path);
      return;
    }
    start.start(choice, path, (String) kinds.getSelectedItem(), element);
  }

  private void showRefusal(@Nullable String reason, @Nullable String path) {
    fileToOpen = path;
    refusal.setText(reason == null ? "" : reason);
    refusal.getAccessibleContext().setAccessibleName(reason);
    refusal.setVisible(reason != null);
    openFile.setVisible(path != null && rules.canOpen(path));
    dialog.fit();
  }

  /// The offer to open a file belongs to the refused path and expires when that input changes.
  private void clearRefusalOnFileEdit() {
    file.getDocument()
        .addDocumentListener(
            new DocumentListener() {
              @Override
              public void insertUpdate(DocumentEvent event) {
                clear();
              }

              @Override
              public void removeUpdate(DocumentEvent event) {
                clear();
              }

              @Override
              public void changedUpdate(DocumentEvent event) {}

              private void clear() {
                if (!retired && Buttons.acts(primary()) && refusal.isVisible())
                  showRefusal(null, null);
              }
            });
  }
}
