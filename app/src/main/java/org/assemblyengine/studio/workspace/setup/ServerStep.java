package org.assemblyengine.studio.workspace.setup;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import org.assemblyengine.studio.contracts.ServerConfiguration;
import org.assemblyengine.studio.contracts.ServerConfiguration.Server;
import org.assemblyengine.studio.contracts.ServersFile;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.ListRows;
import org.assemblyengine.studio.ui.Ui;
import org.jspecify.annotations.Nullable;

/// Choose the server the site is fetched from: one the servers file lists, or a new one.
///
/// The servers file is `servers.json` in Studio's configuration folder unless the person chooses
/// another file or has chosen one in the Servers window. A person who has none yet gets that file
/// made, after they confirm the first server, so the first thing they see is a list with one row:
/// the row that adds a server. Nothing is written here. The change to the file is shown and
/// confirmed in the step that names the site, since a new server must list a site.
final class ServerStep implements WizardStep {
  /// A row of the list: a server, or null for the row that adds one.
  private record Row(@Nullable Server server) {}

  private final Journey journey;
  private final JPanel panel;
  private final JLabel file = Ui.small("", "text-secondary");
  private final DefaultListModel<Row> rows = new DefaultListModel<>();
  private final JList<Row> list = new JList<>(rows);
  private final JTextArea problem = WizardStep.text("startServersProblem", "danger-text");
  // A servers file that is not there yet showed as an empty list under its path, with no word
  // that the file is missing and that adding a server makes it.
  private final JTextArea absent = WizardStep.text("startServersAbsent", "text-secondary");
  private final JButton choose = Buttons.secondary("Choose another file…");
  private long fileChoice;
  private boolean readingSelection;

  ServerStep(Journey journey) {
    this.journey = journey;
    file.setName("startServersFile");
    choose.setName("startServersChoose");
    choose.addActionListener(e -> chooseFile());
    list.setName("startServers");
    list.getAccessibleContext().setAccessibleName("Servers");
    list.setVisibleRowCount(6);
    ListRows.install(list, row -> new ListRows.Cell(describe(row), null));
    list.addListSelectionListener(e -> {
      if (e.getValueIsAdjusting()) return;
      var row = list.getSelectedValue();
      journey.newServer = row != null && row.server() == null;
      journey.serverName = row == null || row.server() == null ? null : row.server().name();
      journey.changed.run();
    });

    var note = WizardStep.text("startServersNote", "text-secondary");
    note.setText(
        "The review of changes to servers.json never shows keys. If you add a server, you enter"
            + " its details after naming the world and review the changes before anything is written.");
    panel =
        WizardStep.page(
            FormLayout.form()
                .field("Servers file", FormLayout.inline(file, choose))
                .full(absent)
                .full(new JScrollPane(list)),
            problem,
            note);
  }

  private static String describe(Row row) {
    if (row.server() == null) return "Add a new server";
    var server = row.server();
    return server.name()
        + "   port "
        + server.port()
        + (server.sandbox() ? ", sandbox" : "")
        + ", "
        + server.sites().size()
        + (server.sites().size() == 1 ? " folder" : " folders");
  }

  /// Where the servers file is read from unless the person chooses: the one they chose in the
  /// Servers window if it is there, else the one in Studio's folder.
  private Path defaultFile() {
    var selected =
        journey
            .preferences
            .serverSelection()
            .map(s -> s.configuration())
            .filter(Files::isRegularFile);
    return selected.orElse(journey.preferences.directory().resolve("servers.json"));
  }

  @Override
  public String title() {
    return "Choose a server";
  }

  @Override
  public String explanation() {
    return "The server holds the world you start from. Studio reads it and stores a copy of the part"
        + " you choose in your own world.";
  }

  @Override
  public JComponent panel() {
    return panel;
  }

  @Override
  public void enter() {
    if (readingSelection || (journey.serversPath != null && journey.serversFile != null)) return;
    if (journey.serversPath == null) journey.serversPath = defaultFile();
    load();
  }

  private void chooseFile() {
    if (journey.closed()) return;
    var chosen =
        journey.browser.file(
            panel, "Choose servers file", "Open servers file", serversPath().getParent(), "json");
    if (chosen.isEmpty() || journey.closed()) return;
    var selection = chosen.get();
    journey.serversPath = selection;
    long choice = ++fileChoice;
    readingSelection = true;
    beginLoad();
    problem.setText("Reading the selected servers file…");
    journey.changed.run();
    journey.work(
        "studio-read-picked-servers",
        () -> {
          try {
            var loaded = ServersFile.openOrNew(selection);
            journey.postIfOpen(() -> {
              if (choice != fileChoice) return;
              readingSelection = false;
              showLoaded(loaded);
            });
          } catch (ServerConfiguration.ReadException unreadable) {
            journey.postIfOpen(() -> {
              if (choice != fileChoice) return;
              readingSelection = false;
              showFailure(unreadable);
            });
          }
        });
  }

  /// Reads the file and fills the list, choosing the server the Servers window chose, or the one
  /// server there is, or the row that adds one.
  void load() {
    fileChoice++;
    readingSelection = false;
    beginLoad();
    try {
      showLoaded(ServersFile.openOrNew(serversPath()));
    } catch (ServerConfiguration.ReadException unreadable) {
      showFailure(unreadable);
    }
  }

  private void beginLoad() {
    file.setText(serversPath().toString());
    file.setToolTipText(serversPath().toString());
    rows.clear();
    absent.setText("");
    absent.setVisible(false);
    journey.serversFile = null;
    journey.serverName = null;
    journey.newServer = false;
  }

  private void showFailure(ServerConfiguration.ReadException unreadable) {
    problem.setText(
        "Studio couldn’t use this servers file: "
            + explainReadFailure(unreadable.reason())
            + " Choose another.");
    journey.changed.run();
  }

  private void showLoaded(ServersFile loaded) {
    journey.serversFile = loaded;
    problem.setText("");
    absent.setText(
        Files.exists(serversPath())
            ? ""
            : "There is no servers file here yet. Adding a server creates it, or choose another"
                + " file.");
    absent.setVisible(!absent.getText().isEmpty());
    var servers = loaded.configuration().servers();
    servers.forEach(server -> rows.addElement(new Row(server)));
    rows.addElement(new Row(null));
    var remembered = journey.preferences.serverSelection();
    int index = rows.size() - 1;
    for (int i = 0; i < servers.size(); i++) {
      boolean remembers =
          remembered.isPresent()
              && remembered.get().serverName().equals(servers.get(i).name())
              && remembered.get().configuration().equals(journey.serversPath);
      if (servers.size() == 1 || remembers) index = i;
    }
    list.setSelectedIndex(index);
    journey.changed.run();
  }

  static String explainReadFailure(ServerConfiguration.Reason reason) {
    return switch (reason) {
      case IO -> "The file cannot be read.";
      case NOT_REGULAR -> "The path does not point to a file.";
      case TOO_LARGE -> "The file is larger than 1 MiB.";
      case INVALID_UTF8 -> "The file is not saved as UTF-8 text.";
      case INVALID_JSON -> "It is not JSON.";
      case INVALID_SCHEMA -> "The file does not contain a valid server list.";
    };
  }

  /// The row chosen, for tests.
  Optional<String> chosen() {
    var row = list.getSelectedValue();
    return row == null ? Optional.empty() : Optional.of(describe(row));
  }

  /// The servers file's path, which entering the step sets before it reads or offers another.
  private Path serversPath() {
    return Objects.requireNonNull(journey.serversPath);
  }

  @Override
  public @Nullable String blocker() {
    if (journey.serversFile == null) return "Choose a servers file Studio can read.";
    return list.getSelectedValue() == null ? "Choose a server in the list." : null;
  }

  @Override
  public String nextLabel() {
    if (journey.newServer) return "Continue with a new server";
    return journey.serverName == null ? "Continue" : "Use selected server";
  }

  @Override
  public void next() {
    journey.advance.run();
  }
}
