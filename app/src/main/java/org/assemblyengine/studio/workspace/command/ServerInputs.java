package org.assemblyengine.studio.workspace.command;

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
import org.assemblyengine.studio.workspace.site.SiteMemory;
import org.jspecify.annotations.Nullable;

/// The servers file and server of a command form: usable inputs, or what is wrong and the ways out
/// of it, never both. Usable inputs may come with a notice of what changed since the site last used
/// them.
///
/// Every form that names a server uses this, so they all start from the same file and server, say
/// the same thing when those are missing, and remember the same thing when a command runs.
public final class ServerInputs {
  /// What the form asks the workspace's Servers window to put right.
  ///
  /// @param configuration the file to act on, or null for the one Studio makes by default
  /// @param trouble what is wrong, which decides what the window does
  public record Recovery(@Nullable Path configuration, ServerChoices.Trouble trouble) {
    String label(boolean world) {
      return switch (trouble) {
        case NO_FILE, FILE_GONE, SERVER_GONE, IN_SITE -> "Add server…";
        case NOT_LISTED -> world ? "Add this world to a server…" : "Add this site to a server…";
        case UNREADABLE -> "Open Servers…";
      };
    }
  }

  /// How many rows this adds to its form, for a form that finds a later row by its place.
  public static final int ROWS = 4;

  private final Path site;
  private boolean world;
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
  private FileBrowser browser = FileBrowser.CHOOSERS;
  private @Nullable SiteMemory memory;
  private Map<String, SiteState.ServerFacts> facts = Map.of();
  private @Nullable Consumer<Recovery> recovery;
  private @Nullable Recovery request;
  private @Nullable JComboBox<String> picker;
  private boolean loading;
  private long generation;

  public ServerInputs(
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
    var fileLabel = "Servers file";
    pathRow = CommandPickers.fileField(path, fileLabel);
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
    form.field(fileLabel, pathRow).field("Server", serverRow).full(message).full(offers);
  }

  public void onRecovery(@Nullable Consumer<Recovery> recovery) {
    this.recovery = recovery;
    recover.setEnabled(recovery != null);
  }

  /// Replaces the platform's file chooser, which needs a person.
  void browser(FileBrowser replacement) {
    browser = replacement;
  }

  /// Where [#remember] keeps the file and server, or null to keep nothing.
  public void rememberIn(@Nullable SiteMemory memory) {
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
  public @Nullable SiteState remembered() {
    return memory == null ? null : memory.state();
  }

  // Where the disk is read before a file is remembered. A test reads it where it stands, so what
  // the site remembers is settled by the time the event thread is next asked, with no waiting.
  private Executor diskReads =
      task -> Thread.ofVirtual().name("studio-remember-server").start(task);

  void readDiskOn(Executor executor) {
    diskReads = Objects.requireNonNull(executor);
  }

  void remember(Path file, String name, SiteState.@Nullable ServerFacts now, boolean keepKnown) {
    reserveChoice(file, name, now, keepKnown).run();
  }

  /// Reserves the choice when confirmed, before any worker has a chance to finish out of order.
  /// Call the returned action on the event thread after validation succeeds. The action checks the
  /// file's location off the event thread and publishes only while this choice is current.
  ///
  /// @param now what the file says of the server, or null when the caller has not read it
  /// @param keepKnown whether what the site already knows of this file and server stays as it is. A
  ///   dry run changes nothing in the world, so it must not be what makes a changed sandbox mark or
  ///   port the known one: only a run confirmed with the change on show does that
  public Runnable reserveChoice(
      Path file, String name, SiteState.@Nullable ServerFacts now, boolean keepKnown) {
    if (memory == null || !file.isAbsolute() || !ServerConfiguration.validName(name))
      return () -> {};
    var kept = memory;
    var state = kept.state();
    var selection = kept.beginServerUpdate();
    return () -> {
      if (memory != kept || !selection.current()) return;
      diskReads.execute(() -> {
        // The reviewed path can move again before it becomes a default.
        if (ServerFileLocation.inSite(site, file)) return;
        var known =
            keepKnown && ServerChoices.remembers(state, file, name) && state.serverFacts() != null
                ? state.serverFacts()
                : now;
        SwingUtilities.invokeLater(() -> {
          if (memory == kept) selection.remember(file, name, known);
        });
      });
    };
  }

  public boolean blocked() {
    return loading || request != null;
  }

  public void show(ServerChoices choices, boolean world) {
    this.world = world;
    show(choices);
  }

  public void show(ServerChoices choices) {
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
    if (problem != null)
      showRecovery(Objects.requireNonNull(request), problem.message()); // set above
    else showPicker(choices);
    changed.run();
  }

  private void showPath(@Nullable Path configuration, ServerChoices.@Nullable Problem problem) {
    // A file that is not there is no input, so its path is said in the message and not kept in
    // the field a command is built from.
    var pathText =
        configuration == null
                || (problem != null && problem.kind() == ServerChoices.Trouble.FILE_GONE)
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
    message.setText(
        world && recoveryRequest.trouble() == ServerChoices.Trouble.NOT_LISTED
            ? "No server in " + recoveryRequest.configuration() + " lists this world."
            : explanation);
    recover.setText(recoveryRequest.label(world));
    recover.setEnabled(recovery != null);
    // Choosing a file comes first, since a person who has one should not be asked to describe a
    // server again. A file that only lacks this site is the exception: adding the site fixes it.
    boolean addSite = recoveryRequest.trouble() == ServerChoices.Trouble.NOT_LISTED;
    offers.removeAll();
    offers.add(addSite ? recover : chooseFile);
    offers.add(Box.createHorizontalStrut(StudioTheme.px("space-8")));
    offers.add(addSite ? chooseFile : recover);
    offers.add(Box.createHorizontalGlue());
    offers.revalidate();
    DialogScaffold.refit(offers);
  }

  private void showPicker(ServerChoices choices) {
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
                JList<?> list, @Nullable Object value, int index, boolean selected, boolean focus) {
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
    Path start =
        request == null || request.configuration() == null ? null : folder(request.configuration());
    browser
        .file(chooseFile, "Choose servers file", "Open servers file", start, "json")
        .ifPresent(this::read);
  }

  /// The folder the troubled file is or was in, when that folder is still there.
  private static @Nullable Path folder(Path configuration) {
    var parent = configuration.toAbsolutePath().getParent();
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
          var choices = ServerChoices.fromFile(site, selected, null, null);
          SwingUtilities.invokeLater(() -> {
            if (editable.getAsBoolean() && ticket == generation) show(choices);
          });
        });
  }
}
