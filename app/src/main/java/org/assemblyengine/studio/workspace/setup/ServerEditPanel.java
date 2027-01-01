package org.assemblyengine.studio.workspace.setup;

import com.formdev.flatlaf.FlatClientProperties;
import java.awt.BorderLayout;
import java.awt.Component;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.contracts.ServerConfiguration;
import org.assemblyengine.studio.contracts.ServerConfiguration.Server;
import org.assemblyengine.studio.contracts.ServerKey;
import org.assemblyengine.studio.contracts.ServersFile;
import org.assemblyengine.studio.contracts.ServersFile.Field;
import org.assemblyengine.studio.contracts.ServersFile.Problem;
import org.assemblyengine.studio.diff.DiffView;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.FilePickers;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.ProblemDetails;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.jspecify.annotations.Nullable;

/// Adds or changes an entry of `servers.json`: a form first, then the change shown as a diff, and
/// the file written only when the person confirms it.
///
/// The diff and every other text on screen come from [ServersFile.Plan], which hides every key. The
/// one place a key is on screen is the key field, which a person types into, shows as dots until
/// they ask to see it, and starts empty when an entry is edited: the key an entry already has is
/// never loaded into a component, so leaving the field empty keeps it.
///
/// The masked diff has no Return default so repeating Return cannot write the change.
final class ServerEditPanel extends DialogScaffold {
  /// What the form edits.
  enum Mode {
    ADD_SERVER("Add server"),
    EDIT_SERVER("Edit server"),
    ADD_SITE("Add site to server"),
    ADD_WORLD("Add world to server");

    private final String title;

    boolean addsFolder() {
      return this == ADD_SITE || this == ADD_WORLD;
    }

    Mode(String title) {
      this.title = title;
    }
  }

  /// Makes a confirmed change; a seam so a test can make the write fail.
  interface Writer {
    void write(ServersFile.Plan plan) throws IOException;
  }

  /// A password field that never answers with its text unless the key is being shown, so nothing
  /// that walks the component tree for text, such as an accessibility tool, reads a key off it.
  static final class KeyField extends JPasswordField {
    KeyField() {
      super(28);
    }

    boolean shown() {
      return getEchoChar() == 0;
    }

    @Override
    @Deprecated
    public String getText() {
      return shown() ? new String(getPassword()) : "•".repeat(getPassword().length);
    }
  }

  /// How many rows the confirmation is tall: the notes above the diff and the diff itself.
  private static final int CONFIRM_ROWS = 16;

  private ServersFile file;
  private final Mode mode;
  private @Nullable Server selected;
  private final Consumer<ServersFile.Plan> onWritten;
  private final Writer writer;
  private final @Nullable String newSite;

  private final JTextField name = new JTextField(28);
  private final JTextField port = new JTextField(8);
  private final JCheckBox sandbox = new JCheckBox("This server is a sandbox");
  private final KeyField key = new KeyField();
  private final JCheckBox showKey = new JCheckBox("Show key");
  private final JTextArea sites = new JTextArea(5, 28);
  private final JTextField site = new JTextField(28);
  private final Prose problems = Prose.small("", "danger-text");
  private final EnumMap<Field, FieldRow> fieldRows = new EnumMap<>(Field.class);
  private final JButton review = Buttons.primary("Show proposed changes");
  private final JPanel confirm = new StudioPanel(new BorderLayout());
  private final JLabel summary = Ui.title("");
  private final JTextArea warnings = WizardStep.text("serverEditWarnings", "warning-text");
  private final JTextArea failure = WizardStep.text("serverEditFailure", "danger-text");
  private final JButton write = Buttons.primary("Save changes");
  private final JButton retry = Buttons.primary("Retry");
  private final JPanel failureDetails = new StudioPanel(new BorderLayout());
  private final JButton back = Buttons.secondary("Back");
  private final JPanel diffHolder = new StudioPanel(new BorderLayout());
  private final JPanel formPage;
  private ServersFile.@Nullable Plan plan;
  private boolean writing;
  private boolean refreshing;
  private boolean needsFreshFile;
  // The confirmation was shown without the form, whose one question the caller had answered. Back
  // would lead to that question again, so Cancel is the way back.
  private boolean formSkipped;

  ServerEditPanel(
      ServersFile file, Mode mode, @Nullable Server selected, Runnable onWritten, Writer writer) {
    this(file, mode, selected, null, ignored -> onWritten.run(), writer);
  }

  /// @param newSite the folder of a site that Studio creates once the change is confirmed, which
  ///   the form lists and the confirmation does not warn is missing, or null
  ServerEditPanel(
      ServersFile file,
      Mode mode,
      @Nullable Server selected,
      @Nullable String newSite,
      Consumer<ServersFile.Plan> onWritten,
      Writer writer) {
    super(Width.WIDE, Risk.ORDINARY);
    this.newSite = newSite;
    this.file = file;
    this.mode = mode;
    this.selected = selected;
    this.onWritten = onWritten;
    this.writer = writer;
    if (mode != Mode.ADD_SERVER && selected == null) {
      throw new IllegalArgumentException(mode.title + " needs a server");
    }
    setName("serverEdit");
    closeLabel("Cancel").closeButton().setName("serverEditCancel");
    review.setName("serverEditReview");
    problems.setName("serverEditProblems");
    problems.setVisible(false);
    write.setName("serverEditWrite");
    write.setDefaultCapable(false);
    retry.setName("serverEditRetry");
    retry.setActionCommand("servers.retry-preview");
    retry.setDefaultCapable(false);
    retry.addActionListener(event -> readAndReview());
    back.setName("serverEditBack");
    review.addActionListener(e -> review());
    write.addActionListener(e -> write());
    back.addActionListener(e -> showForm());
    back.setVisible(false);
    secondary(back);
    formPage = form();
    confirmCard();
    showForm();
    // The wizard has asked for the site's folder already. Asking for it again here, before the
    // change, was a second question with the same answer, so the change is shown at once. A form
    // with a problem still opens on the form, where it can be put right.
    if (mode.addsFolder() && newSite != null) {
      review();
      formSkipped = plan != null;
      back.setVisible(!formSkipped);
    }
  }

  /// Shows the panel in a modal dialog over `parent`.
  static JDialog show(
      Component parent,
      ServersFile file,
      Mode mode,
      @Nullable Server selected,
      Runnable onWritten) {
    return show(parent, file, mode, selected, null, onWritten);
  }

  static JDialog show(
      Component parent,
      ServersFile file,
      Mode mode,
      @Nullable Server selected,
      @Nullable String newSite,
      Runnable onWritten) {
    return show(parent, file, mode, selected, newSite, ignored -> onWritten.run());
  }

  /// Reports the plan after it has been written so the wizard can verify the confirmed entry.
  static JDialog show(
      Component parent,
      ServersFile file,
      Mode mode,
      @Nullable Server selected,
      @Nullable String newSite,
      Consumer<ServersFile.Plan> onWritten) {
    var panel =
        new ServerEditPanel(file, mode, selected, newSite, onWritten, ServersFile.Plan::write);
    return panel.showModal(parent, mode.title);
  }

  private JPanel form() {
    name.setName("serverEditName");
    port.setName("serverEditPort");
    sandbox.setName("serverEditSandbox");
    key.setName("serverEditKey");
    showKey.setName("serverEditShowKey");
    sites.setName("serverEditSites");
    site.setName("serverEditSite");
    key.getAccessibleContext().setAccessibleName("Key");
    sites.getAccessibleContext().setAccessibleName(newSite == null ? "Sites" : "Worlds");

    var form = FormLayout.form();
    if (mode.addsFolder()) {
      if (newSite != null) site.setText(newSite);
      var choose = Buttons.secondary("Choose folder…");
      choose.addActionListener(e -> chooseFolder(path -> site.setText(path.toString())));
      form.full(Prose.of("Server: " + selected().name(), "text-primary"));
      site.putClientProperty(
          FlatClientProperties.PLACEHOLDER_TEXT,
          mode == Mode.ADD_WORLD ? "e.g. /worlds/harbor" : "e.g. /sites/harbor");
      field(
          form,
          Field.SITES,
          mode == Mode.ADD_WORLD ? "World folder (absolute path)" : "Site folder (absolute path)",
          FormLayout.inline(site, choose),
          site,
          null);
    } else {
      showKey.addActionListener(e -> key.setEchoChar(showKey.isSelected() ? 0 : '•'));
      var scroll = new JScrollPane(sites);
      var add = Buttons.secondary("Add folder…");
      add.setName("serverEditAddFolder");
      add.addActionListener(e ->
          chooseFolder(path -> {
            var existing = sites.getText();
            sites.setText(
                existing.isBlank() ? path.toString() : existing.stripTrailing() + "\n" + path);
          }));
      name.putClientProperty(FlatClientProperties.PLACEHOLDER_TEXT, "e.g. sandbox-east");
      port.putClientProperty(FlatClientProperties.PLACEHOLDER_TEXT, "e.g. 25565");
      key.putClientProperty(FlatClientProperties.PLACEHOLDER_TEXT, "Paste server key");
      field(form, Field.NAME, "Server name", name, name, null);
      field(form, Field.PORT, "Port", port, port, null);
      form.full(sandbox);
      field(
          form,
          Field.KEY,
          "Key",
          key,
          key,
          mode == Mode.EDIT_SERVER
              ? "Leave blank to keep the existing key."
              : "Copy the key from your server.");
      form.full(showKey);
      field(
          form,
          Field.SITES,
          newSite == null ? "Sites" : "Worlds",
          scroll,
          sites,
          newSite == null
              ? "One absolute path per line, e.g. /sites/harbor."
              : "One absolute path per line, e.g. /worlds/harbor.");
      form.full(Ui.row(StudioTheme.px("space-8"), add, Box.createHorizontalGlue()));
      if (mode == Mode.EDIT_SERVER) {
        var saved = selected();
        name.setText(saved.name());
        port.setText(Integer.toString(saved.port()));
        sandbox.setSelected(saved.sandbox());
        sites.setText(String.join("\n", saved.sites()));
      } else if (newSite != null) {
        sites.setText(newSite);
      }
    }
    return form.full(problems);
  }

  private void field(
      FormLayout.Form form,
      Field field,
      String label,
      JComponent control,
      JTextComponent input,
      @Nullable String help) {
    var row = FormLayout.form().field(label, control, help == null ? "" : help);
    // The one row above was given a label and a hint, empty when there is no help.
    Objects.requireNonNull(row.labelAt(0, 0)).setLabelFor(input);
    var hint = Objects.requireNonNull(row.hintAt(0, 0));
    hint.setName(input.getName() + "Problem");
    var fieldRow = new FieldRow(input, hint, help);
    fieldRows.put(field, fieldRow);
    fieldRow.show(null);
    form.full(row);
    input
        .getDocument()
        .addDocumentListener(
            new DocumentListener() {
              public void insertUpdate(DocumentEvent event) {
                clear();
              }

              public void removeUpdate(DocumentEvent event) {
                clear();
              }

              public void changedUpdate(DocumentEvent event) {
                clear();
              }

              private void clear() {
                fieldRow.show(null);
                problems.setVisible(false);
                SwingUtilities.invokeLater(ServerEditPanel.this::fit);
              }
            });
  }

  private record FieldRow(JTextComponent input, Prose hint, @Nullable String help) {
    void show(@Nullable String error) {
      String text = error == null ? help : error;
      hint.setText(text == null ? "" : text);
      hint.setVisible(text != null);
      StudioTheme.fg(hint, error == null ? "text-secondary" : "danger-text");
      input.putClientProperty(FlatClientProperties.OUTLINE, error == null ? null : "error");
      input.getAccessibleContext().setAccessibleDescription(text);
    }
  }

  /// The server being changed. Only adding a server goes without one, and the constructor refuses
  /// the other modes without one.
  private Server selected() {
    return Objects.requireNonNull(selected);
  }

  private String heading() {
    return switch (mode) {
      case ADD_SERVER -> "Enter the new server’s details.";
      case EDIT_SERVER -> "Update the saved details for " + selected().name() + ".";
      case ADD_SITE -> "Choose a site to list under " + selected().name() + ".";
      case ADD_WORLD -> "Choose a world to list under " + selected().name() + ".";
    };
  }

  private void confirmCard() {
    confirm.setName("serverEditConfirm");
    confirm.setOpaque(false);
    summary.setName("serverEditSummary");
    var note = WizardStep.text("serverEditNote", "text-secondary");
    note.setText(
        "Nothing is written until you confirm. Keys are hidden here, and a key that changes shows as changed.");
    var top = new StudioPanel();
    top.setOpaque(false);
    top.setLayout(new BoxLayout(top, BoxLayout.Y_AXIS));
    summary.setAlignmentX(Component.LEFT_ALIGNMENT);
    note.setAlignmentX(Component.LEFT_ALIGNMENT);
    warnings.setAlignmentX(Component.LEFT_ALIGNMENT);
    failure.setAlignmentX(Component.LEFT_ALIGNMENT);
    failureDetails.setAlignmentX(Component.LEFT_ALIGNMENT);
    failureDetails.setOpaque(false);
    top.add(summary);
    top.add(note);
    top.add(warnings);
    top.add(failure);
    top.add(failureDetails);
    diffHolder.setOpaque(false);
    var middle = new StudioPanel(new BorderLayout(0, StudioTheme.px("space-12")));
    middle.setOpaque(false);
    middle.add(top, BorderLayout.NORTH);
    middle.add(diffHolder, BorderLayout.CENTER);
    confirm.add(middle, BorderLayout.CENTER);
  }

  /// Leaves any corrections in the form and makes Review change the Return action again.
  private void showForm() {
    plan = null;
    heading(heading());
    intro(file.path().toString());
    body(formPage);
    primary(review);
    back.setVisible(false);
    useDefault();
    fit();
  }

  private void showConfirm() {
    heading("Confirm the change to " + file.path().getFileName() + ".");
    intro(file.path().toString());
    fill(confirm, CONFIRM_ROWS);
    primary(write);
    back.setVisible(!formSkipped);
    useDefault();
    fit();
  }

  private void useDefault() {
    var root = getRootPane();
    if (root != null) root.setDefaultButton(defaultButton());
  }

  @Override
  public @Nullable JButton defaultButton() {
    return plan == null ? super.defaultButton() : null;
  }

  private void chooseFolder(Consumer<Path> accept) {
    // Keep the link path so the confirmation can show how the site will be listed.
    FilePickers.folder(
            this,
            mode == Mode.ADD_WORLD || newSite != null
                ? "Choose world folder"
                : "Choose site folder",
            mode == Mode.ADD_WORLD || newSite != null ? "Use world folder" : "Use site folder",
            null)
        .ifPresent(accept);
  }

  /// Builds the plan from the form and, when it is valid, shows the change for confirmation.
  void review() {
    if (refreshing) return;
    if (needsFreshFile) {
      readAndReview();
      return;
    }
    var found = new ArrayList<Problem>();
    var made = planFromForm(found);
    if (made != null && made.changesNothing()) {
      found.add(new Problem(Field.FILE, "That leaves the file as it is."));
    } else if (made != null) {
      found.addAll(made.fieldProblems());
    }
    showProblems(found);
    if (!found.isEmpty()) return;
    // The form gives no plan only when it has added a problem.
    plan = Objects.requireNonNull(made);
    summary.setText(made.summary());
    warnings.setText(String.join("\n", warningsFor(made)));
    failure.setText("");
    failureDetails.removeAll();
    write.setEnabled(true);
    write.setToolTipText(null);
    back.setEnabled(true);
    diffHolder.removeAll();
    diffHolder.add(
        new DiffView(
            file.path().getFileName().toString(), made.maskedBefore(), made.maskedAfter()));
    diffHolder.setVisible(true);
    diffHolder.revalidate();
    diffHolder.repaint();
    showConfirm();
    back.requestFocusInWindow();
  }

  private void showProblems(List<Problem> found) {
    var byField = new EnumMap<Field, String>(Field.class);
    for (var problem : found)
      byField.merge(problem.field(), problem.message(), (first, next) -> first + "\n" + next);
    fieldRows.forEach((field, row) -> row.show(byField.get(field)));
    String fileError = byField.get(Field.FILE);
    problems.setText(fileError == null ? "" : fileError);
    problems.setVisible(fileError != null);
    fit();
    for (var field : Field.values()) {
      if (byField.containsKey(field) && fieldRows.containsKey(field)) {
        fieldRows.get(field).input().requestFocusInWindow();
        break;
      }
    }
  }

  /// The plan's warnings, where the one that says the new site's folder is missing is replaced by
  /// what will happen to it, since Studio makes the folder once the change is written.
  private List<String> warningsFor(ServersFile.Plan made) {
    var shown = new ArrayList<String>();
    for (var warning : made.warnings()) {
      shown.add(
          newSite != null && warning.equals(newSite + " is not a folder on this machine.")
              ? "This lists " + newSite + ". Studio creates the world when you confirm the fetch."
              : warning);
    }
    return shown;
  }

  private ServersFile.@Nullable Plan planFromForm(List<Problem> found) {
    if (mode.addsFolder()) {
      var path = site.getText().strip();
      if (path.isEmpty()) {
        found.add(
            new Problem(
                Field.SITES,
                mode == Mode.ADD_WORLD ? "Enter the world’s folder." : "Enter the site’s folder."));
        return null;
      }
      return file.addSite(selected().name(), path);
    }
    int number;
    try {
      number = Integer.parseInt(port.getText().strip());
    } catch (NumberFormatException e) {
      number = 0;
    }
    var secret = key.getPassword();
    ServerKey wanted;
    try {
      wanted =
          secret.length > 0
              ? new ServerKey(new String(secret))
              : mode == Mode.EDIT_SERVER ? selected().key() : null;
    } finally {
      Arrays.fill(secret, '\0');
    }
    var lines = new ArrayList<String>();
    for (var line : sites.getText().split("\n")) if (!line.isBlank()) lines.add(line.strip());
    var server = new Server(name.getText().strip(), number, sandbox.isSelected(), lines, wanted);
    return mode == Mode.ADD_SERVER ? file.add(server) : file.replace(selected().name(), server);
  }

  private void write() {
    if (writing || plan == null || !write.isEnabled()) return;
    writing = true;
    write.setEnabled(false);
    write.setToolTipText("Wait for the servers file to finish saving.");
    back.setEnabled(false);
    closeButton().setEnabled(false);
    failure.setText("");
    var confirmed = plan;
    new SwingWorker<Void, Void>() {
      @Override
      protected Void doInBackground() throws IOException {
        writer.write(confirmed);
        return null;
      }

      @Override
      protected void done() {
        writing = false;
        closeButton().setEnabled(true);
        try {
          get();
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          return;
        } catch (ExecutionException e) {
          var cause = e.getCause();
          needsFreshFile = true;
          var headline = writeFailure(cause);
          String detail =
              cause instanceof IOException io && io.getCause() != null
                  ? io.getCause().getMessage()
                  : null;
          showRetry(headline, detail);
          return;
        }
        dismiss();
        onWritten.accept(confirmed);
      }
    }.execute();
  }

  @Override
  protected boolean canDismiss() {
    return !writing;
  }

  private static @Nullable String writeFailure(@Nullable Throwable cause) {
    if (cause instanceof NewerWorld.Refused)
      return "This servers file is inside a world folder. Studio can’t change it there. "
          + "Choose a servers.json outside the world, such as the one in Studio’s configuration folder.";
    if (cause instanceof ServersFile.ChangedException
        || cause instanceof ServersFile.WriteException) return cause.getMessage();
    return "Studio couldn’t save the servers file.";
  }

  private void showRetry(@Nullable String headline, @Nullable String detail) {
    failure.setText(headline);
    failureDetails.removeAll();
    if (detail != null && !detail.isBlank())
      failureDetails.add(ProblemDetails.disclosure("serverEditFailureDetails", detail));
    diffHolder.setVisible(false);
    retry.setEnabled(true);
    back.setEnabled(true);
    primary(retry);
    revalidate();
    fit();
    retry.requestFocusInWindow();
  }

  private void readAndReview() {
    if (refreshing) return;
    var path = file.path();
    boolean confirming = plan != null;
    refreshing = true;
    retry.setEnabled(false);
    review.setEnabled(false);
    back.setEnabled(false);
    if (confirming) failure.setText("Reading the current servers file…");
    new SwingWorker<ServersFile, Void>() {
      @Override
      protected ServersFile doInBackground() throws ServerConfiguration.ReadException {
        return ServersFile.openOrNew(path);
      }

      @Override
      protected void done() {
        refreshing = false;
        if (dismissed()) return;
        review.setEnabled(true);
        try {
          var fresh = get();
          if (selected != null) {
            String name = selected.name();
            var matching =
                fresh.configuration().servers().stream()
                    .filter(server -> server.name().equals(name))
                    .findFirst();
            if (matching.isEmpty()) {
              refreshFailed(confirming, name + " is no longer listed in the servers file.");
              return;
            }
            selected = matching.orElseThrow();
          }
          file = fresh;
          needsFreshFile = false;
          showForm();
          review();
        } catch (InterruptedException interrupted) {
          Thread.currentThread().interrupt();
          refreshFailed(confirming, "Studio couldn’t finish reading the servers file.");
        } catch (ExecutionException unreadable) {
          refreshFailed(confirming, "Studio couldn’t read the current servers file.");
        }
      }
    }.execute();
  }

  private void refreshFailed(boolean confirming, String message) {
    if (confirming) showRetry(message, null);
    else showProblems(List.of(new Problem(Field.FILE, message)));
  }
}
