package org.assemblyengine.studio.workspace;

import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.contracts.ServerConfiguration;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;

/// The servers file and server of a command form: usable inputs, or what is wrong and the ways out
/// of it, never both. Usable inputs may come with a notice of what changed since the site last used
/// them.
///
/// Every form that names a server uses this, so they all start from the same file and server, say
/// the same thing when those are missing, and remember the same thing when a command runs.
final class ServerInputs {
  /// What the form asks the workspace's Servers window to put right.
  ///
  /// @param configuration the file to act on, or null for the one Studio makes by default
  /// @param trouble what is wrong, which decides what the window does
  record Recovery(Path configuration, CommandDefaults.Trouble trouble) {
    String label() {
      return switch (trouble) {
        case NO_FILE, FILE_GONE, SERVER_GONE, IN_SITE -> "Add server…";
        case NOT_LISTED -> "Add this site to a server…";
        case UNREADABLE -> "Open Servers…";
      };
    }
  }

  /// How many rows this adds to its form, for a form that finds a later row by its place.
  static final int ROWS = 4;

  private final Path site;
  private final JTextField path;
  private final JTextField server;
  private final FormLayout.Inline pathRow;
  private final FormLayout.Slot serverRow;
  private final Prose message = Prose.small("", "text-secondary");
  private final JButton chooseFile = Buttons.secondary("Choose a servers file…");
  private final JButton recover = Buttons.secondary("");
  private final JPanel offers;
  private final Consumer<JComponent> register;
  private final BooleanSupplier editable;
  private final Runnable changed;
  private Journey.Browser browser = Journey.CHOOSERS;
  private SiteMemory memory;
  private Map<String, SiteState.ServerFacts> facts = Map.of();
  private Consumer<Recovery> recovery;
  private Recovery request;
  private JComboBox<String> picker;
  private boolean loading;
  private long generation;

  ServerInputs(
      FormLayout.Form form,
      Path site,
      JTextField path,
      JTextField server,
      Consumer<JComponent> register,
      BooleanSupplier editable,
      Runnable changed) {
    this.site = site;
    this.path = path;
    this.server = server;
    this.register = register;
    this.editable = editable;
    this.changed = changed;
    pathRow = CommandPickers.fileField(path);
    serverRow = FormLayout.slot(server);
    offers = new StudioPanel();
    offers.setOpaque(false);
    offers.setLayout(new BoxLayout(offers, BoxLayout.X_AXIS));
    message.setVisible(false);
    offers.setVisible(false);
    message.setName(path.getName() + "Problem");
    chooseFile.setName(path.getName() + "ChooseFile");
    recover.setName(path.getName() + "Recovery");
    chooseFile.addActionListener(e -> browse());
    recover.addActionListener(e -> {
      if (request != null && recovery != null) recovery.accept(request);
    });
    register.accept(chooseFile);
    register.accept(recover);
    form.field("Servers file", pathRow).field("Server", serverRow).full(message).full(offers);
  }

  void onRecovery(Consumer<Recovery> recovery) {
    this.recovery = recovery;
    recover.setEnabled(recovery != null);
  }

  /// Replaces the platform's file chooser, which needs a person.
  void browser(Journey.Browser replacement) {
    browser = replacement;
  }

  /// Where [#remember] keeps the file and server, or null to keep nothing.
  void rememberIn(SiteMemory memory) {
    this.memory = memory;
  }

  /// Remembers the file and server a command has just been confirmed with, so the site's next form
  /// starts with them. The path and the name are kept, and the server's sandbox mark and port so a
  /// later change to them is noticed. The key is never kept.
  ///
  /// @param keepKnown whether to keep the sandbox mark and port the site already has for this file
  ///   and server, as a command that only asks the server what would happen does, so a change to
  ///   them is still said before a command that changes the world
  void remember(boolean keepKnown) {
    if (blocked()) return;
    try {
      var name = server.getText().strip();
      remember(Path.of(path.getText()), name, facts.get(name), keepKnown);
    } catch (InvalidPathException unusable) {
      // The command was built from this path, so this is a path nothing could have run with.
    }
  }

  /// What the site remembers now, for the event thread to hand to the checks below.
  SiteState remembered() {
    return memory == null ? null : memory.state();
  }

  /// What differs between a reviewed server and what the site remembers of that file and name, or
  /// null. A server the site does not remember under that file has nothing to differ from. Reads
  /// the disk, so not for the event thread.
  ///
  /// @param state what the site remembers, or null
  /// @param file the reviewed servers file, by its real path
  static String changedSince(SiteState state, Path file, String name, SiteState.ServerFacts now) {
    return remembers(state, file, name)
        ? CommandDefaults.changed(file, name, state.serverFacts(), now)
        : null;
  }

  private static boolean remembers(SiteState state, Path file, String name) {
    if (state == null || state.serversFile() == null || !name.equals(state.server())) return false;
    Path remembered = state.serversFile();
    try {
      remembered = remembered.toRealPath();
      file = file.toRealPath();
    } catch (java.io.IOException | RuntimeException gone) {
      // A file that cannot be resolved is compared by the path it was remembered under.
    }
    return remembered.equals(file);
  }

  // Counts the requests to remember, so that of two the later is the one kept.
  private long remembering;
  // Where the disk is read before a file is remembered. A test reads it where it stands, so what
  // the site remembers is settled by the time the event thread is next asked, with no waiting.
  private Executor diskReads =
      task -> Thread.ofVirtual().name("studio-remember-server").start(task);

  void readDiskOn(Executor executor) {
    diskReads = Objects.requireNonNull(executor);
  }

  /// Remembers a file and server for the site. Whether the file may be remembered is read from the
  /// disk, off the event thread, so the site has it a moment after this returns.
  ///
  /// @param now what the file says of the server, or null when the caller has not read it
  /// @param keepKnown whether what the site already knows of this file and server stays as it is. A
  ///   dry run changes nothing in the world, so it must not be what makes a changed sandbox mark or
  ///   port the known one: only a run confirmed with the change on show does that
  void remember(Path file, String name, SiteState.ServerFacts now, boolean keepKnown) {
    if (memory == null || !file.isAbsolute() || !ServerConfiguration.validName(name)) return;
    var kept = memory;
    var state = kept.state();
    long ticket = ++remembering;
    diskReads.execute(() -> {
      // Whatever led here, a file in the site is not one the site may come back to.
      if (CommandDefaults.inSite(site, file)) return;
      var known =
          keepKnown && remembers(state, file, name) && state.serverFacts() != null
              ? state.serverFacts()
              : now;
      SwingUtilities.invokeLater(() -> {
        if (ticket == remembering && memory == kept) {
          kept.update(current -> current.withServers(file, name, known));
        }
      });
    });
  }

  boolean blocked() {
    return loading || request != null;
  }

  void show(CommandDefaults.ServerChoices choices) {
    generation++;
    loading = false;
    var configuration = choices.configuration();
    var problem = choices.problem();
    facts = choices.facts();
    boolean troubled = problem != null;
    request = problem == null ? null : new Recovery(configuration, problem.kind());
    pathRow.setVisible(!troubled);
    serverRow.setVisible(!troubled);
    message.setVisible(troubled || choices.notice() != null);
    if (!troubled) message.setText(choices.notice() == null ? "" : choices.notice());
    // A notice sits beside inputs that look ready, so it has to stand out from their hints.
    StudioTheme.fg(message, troubled ? "text-secondary" : "warning-text");
    offers.setVisible(troubled);
    showPath(configuration, problem);
    if (problem != null) showRecovery(request, problem.message());
    else showPicker(choices);
    changed.run();
  }

  private void showPath(Path configuration, CommandDefaults.Problem problem) {
    // A file that is not there is no input, so its path is said in the message and not kept in
    // the field a command is built from.
    var pathText =
        configuration == null
                || (problem != null && problem.kind() == CommandDefaults.Trouble.FILE_GONE)
            ? ""
            : configuration.toString();
    if (!path.getText().equals(pathText)) {
      // Document listeners can regenerate the preview synchronously. Clear the old server first.
      server.setText("");
      path.setText(pathText);
    }
    path.setToolTipText(pathText);
  }

  private void showRecovery(Recovery recoveryRequest, String explanation) {
    server.setText("");
    message.setText(explanation);
    recover.setText(recoveryRequest.label());
    recover.setEnabled(recovery != null);
    // Choosing a file comes first, since a person who has one should not be asked to describe a
    // server again. A file that only lacks this site is the exception: adding the site fixes it.
    boolean addSite = recoveryRequest.trouble() == CommandDefaults.Trouble.NOT_LISTED;
    offers.removeAll();
    offers.add(addSite ? recover : chooseFile);
    offers.add(Box.createHorizontalStrut(StudioTheme.px("space-8")));
    offers.add(addSite ? chooseFile : recover);
    offers.add(Box.createHorizontalGlue());
    offers.revalidate();
    DialogScaffold.refit(offers);
  }

  private void showPicker(CommandDefaults.ServerChoices choices) {
    if (picker == null) {
      register.accept(
          CommandPickers.file(
              path, "Choose servers file", "Open servers file", "json", () -> browser, this::read));
      picker = CommandPickers.choices(server, choices.matching(), choices.preferred());
      register.accept(picker);
      picker.setRenderer(
          new DefaultListCellRenderer() {
            @Override
            public java.awt.Component getListCellRendererComponent(
                JList<?> list, Object value, int index, boolean selected, boolean focus) {
              return super.getListCellRendererComponent(
                  list, value == null ? "Choose a server" : value, index, selected, focus);
            }
          });
    } else {
      CommandPickers.choices(server, choices.matching(), choices.preferred());
    }
    if (picker.getSelectedItem() == null) {
      picker.getAccessibleContext().setAccessibleName("Server: choose a server");
    }
  }

  /// Asks for a servers file and reads it in place, so the form the person opened stays open.
  private void browse() {
    if (!editable.getAsBoolean()) return;
    Path start = request == null || request.configuration() == null ? null : folder();
    browser
        .file(chooseFile, "Choose servers file", "Open servers file", start, "json")
        .ifPresent(this::read);
  }

  /// The folder the troubled file is or was in, when that folder is still there.
  private Path folder() {
    var parent = request.configuration().toAbsolutePath().getParent();
    return parent != null && Files.isDirectory(parent) ? parent : null;
  }

  private void read(Path selected) {
    long ticket = ++generation;
    loading = true;
    server.setText("");
    changed.run();
    Thread.ofVirtual()
        .name("studio-command-servers")
        .start(() -> {
          var choices = CommandDefaults.readServers(site, selected, null, null);
          SwingUtilities.invokeLater(() -> {
            if (editable.getAsBoolean() && ticket == generation) show(choices);
          });
        });
  }
}
