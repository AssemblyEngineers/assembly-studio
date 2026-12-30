package org.assemblyengine.studio.workspace.setup;

import com.formdev.flatlaf.FlatClientProperties;
import java.awt.Component;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.swing.Box;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import org.assemblyengine.studio.contracts.ServerConfiguration;
import org.assemblyengine.studio.contracts.ServerConfiguration.Server;
import org.assemblyengine.studio.contracts.ServersFile;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.FilePickers;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.ListRows;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.workspace.command.DetailSlot;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.command.ServerChoices;
import org.assemblyengine.studio.workspace.command.ServerFileLocation;
import org.assemblyengine.studio.workspace.command.ServerInputs;
import org.assemblyengine.studio.workspace.command.SiteServerChoice;
import org.jspecify.annotations.Nullable;

/** Inspects local configuration without exposing credentials or contacting a server. */
public final class ServerConfigurationPanel extends DialogScaffold {
  interface Reader {
    ServerConfiguration read(Path path) throws ServerConfiguration.ReadException;
  }

  interface Store {
    void save(Path path, String name) throws IOException;
  }

  /// Shows a change to the servers file for confirmation and calls `written` once it is written.
  /// The production one is [ServerEditPanel]; a test replaces it, since a form needs a person.
  @FunctionalInterface
  interface Editing {
    JDialog edit(
        Component parent,
        ServersFile file,
        ServerEditPanel.Mode mode,
        @Nullable Server selected,
        @Nullable String newSite,
        Runnable written);
  }

  /// The site of the window that opened this one.
  @FunctionalInterface
  interface SiteServer {
    /// Offers the site a server of `file`.
    ///
    /// @param answer told on the event thread what became of the offer, once the site has checked
    ///   the file and taken the server or not. The window says the site uses the server only then.
    void use(Path file, Server server, Consumer<SiteServerChoice.Outcome> answer);
  }

  /// A change a command form asked for, which the site takes up once the file is read again.
  ///
  /// @param before the names the file had before the change
  /// @param name the server the change was made to, or null when it added one
  private record Adopting(Set<String> before, @Nullable String name) {
    static Adopting afterEdit(ServersFile file, @Nullable String name) {
      var before = new HashSet<String>();
      file.configuration().servers().forEach(server -> before.add(server.name()));
      return new Adopting(Set.copyOf(before), name);
    }

    @Nullable Server findIn(List<Server> servers) {
      Server found = null;
      for (var server : servers) {
        boolean wanted =
            name != null ? server.name().equals(name) : !before.contains(server.name());
        if (!wanted) continue;
        // Two new names mean someone else edited the file too. Neither server is surely ours.
        if (found != null) return null;
        found = server;
      }
      return found;
    }
  }

  /// How many servers the list shows before it scrolls.
  private static final int SERVER_ROWS = 5;

  private final Reader reader;
  private final @Nullable Store store;
  private final JTextField path = new JTextField();
  private final DefaultListModel<Server> model = new DefaultListModel<>();
  private final JList<Server> servers = new JList<>(model);
  private final FormLayout.Form listRow = FormLayout.form();
  private final FormLayout.Form detailsRow = FormLayout.form();
  private final Prose pathHint;
  private final Prose details = Prose.mono("", "text-primary");
  private final Prose status = Prose.of("", "text-primary");
  private final JPanel loadDetails = DetailSlot.create();
  private final Prose saved = Prose.of("", "text-secondary");
  private final JButton browse = Buttons.secondary("Choose file…");
  private final JButton load = Buttons.secondary("Load");
  private final JPanel editing;
  private final JButton remember = primary("Use this server");
  private final JButton addServer = Buttons.secondary("Add server…");
  private final JButton editServer = Buttons.secondary("Edit server…");
  private final JButton addSite = Buttons.secondary("Add site…");
  private boolean world;
  private @Nullable Path openSite;
  private @Nullable SiteServer siteServer;
  private @Nullable Adopting adopting;
  private Editing editForm = ServerEditPanel::show;
  private @Nullable JDialog editor;
  private @Nullable SwingWorker<?, ?> worker;
  private @Nullable Path loadedPath;
  private boolean updatingPath;

  private record Loaded(Path path, ServerConfiguration configuration) {}

  private @Nullable Path siteToList;
  private @Nullable Path newFilePath;
  private long generation;
  private boolean closed;
  private boolean saving;

  /// @param site the folder of the open site
  /// @param siteServer the open site, which is told the server chosen or put right for it
  static JDialog show(
      Component parent,
      @Nullable StudioPreferences preferences,
      Path site,
      boolean world,
      SiteServer siteServer) {
    var panel = new ServerConfigurationPanel(preferences);
    panel.onUsed(site, siteServer, world);
    return panel.show(parent, "Servers");
  }

  void editing(Editing replacement) {
    editForm = replacement;
  }

  void onUsed(Path site, SiteServer siteServer) {
    onUsed(site, siteServer, false);
  }

  void onUsed(Path site, SiteServer siteServer, boolean world) {
    this.world = world;
    addSite.setText(world ? "Add world…" : "Add site…");
    this.openSite = site;
    this.siteServer = siteServer;
  }

  private ServerEditPanel.Mode addMode() {
    return world ? ServerEditPanel.Mode.ADD_WORLD : ServerEditPanel.Mode.ADD_SITE;
  }

  /// Whether the open site may be offered a server: only one whose entry lists it. The Engine
  /// refuses any other, so remembering one would block every command form of the site.
  private boolean offered(Server server) {
    return siteServer != null && openSite != null && ServerChoices.lists(openSite, server);
  }

  // Counts the offers, so that the answer to one made before the latest is not what is shown.
  private long offers;

  /// Offers the open site a server it lists and shows what became of it when the site answers.
  ///
  /// @param said what to say of each outcome, or null to leave the status as it is
  private void offer(Server server, Function<SiteServerChoice.Outcome, @Nullable String> said) {
    long offer = ++offers;
    // A server is offered only where there is a site to take it and a loaded file to name it from.
    Objects.requireNonNull(siteServer)
        .use(
            Objects.requireNonNull(loadedPath),
            server,
            outcome -> {
              if (closed || offer != offers) return;
              var text = said.apply(outcome);
              if (text != null) status.setText(text);
            });
  }

  ServerConfigurationPanel(@Nullable StudioPreferences preferences) {
    this(
        ServerConfiguration::read,
        preferences == null ? null : preferences::setServerSelection,
        preferences == null ? null : preferences.serverSelection().orElse(null));
  }

  ServerConfigurationPanel(
      Reader reader, @Nullable Store store, StudioPreferences.@Nullable ServerSelection selection) {
    super(Width.WIDE, Risk.ORDINARY);
    heading("Choose a servers file to view or edit.");
    this.reader = reader;
    this.store = store;
    intro(
        "Choose a server configuration to view or edit it. No server is contacted. Studio hides keys and shows each file change before you confirm it. A listed server may be offline.");
    Objects.requireNonNull(introText()).setName("serverConfigurationBoundary");
    path.setName("serverConfigurationPath");
    path.putClientProperty(FlatClientProperties.PLACEHOLDER_TEXT, "e.g. /config/servers.json");
    browse.setName("serverConfigurationBrowse");
    load.setName("serverConfigurationLoad");
    saved.setName("serverConfigurationSaved");
    showSaved(
        selection == null ? null : selection.configuration(),
        selection == null ? null : selection.serverName());
    status.setName("serverConfigurationStatus");
    status.getAccessibleContext().setAccessibleName("Status");
    status.setText(
        selection == null
            ? "Choose a servers file to get started."
            : "Load the file to see its servers.");
    configureServerList();
    remember.setName("serverConfigurationRemember");
    remember.setVisible(false);
    closeLabel("Close").closeButton().setName("serverConfigurationClose");
    addServer.setName("serverConfigurationAddServer");
    editServer.setName("serverConfigurationEditServer");
    addSite.setName("serverConfigurationAddSite");
    listRow.field("Servers", new JScrollPane(servers));
    Objects.requireNonNull(listRow.labelAt(0, 0)).setLabelFor(servers);
    detailsRow.field("Selected server", details);
    editing =
        Ui.row(
            StudioTheme.px("space-8"), addServer, editServer, addSite, Box.createHorizontalGlue());
    var form =
        FormLayout.form()
            .field("Configuration file (absolute path)", FormLayout.inline(path, browse, load), "")
            .full(saved)
            .full(status)
            .full(loadDetails)
            .full(listRow)
            .full(editing)
            .full(detailsRow);
    // The first row was given a hint, empty until the path is wrong.
    pathHint = Objects.requireNonNull(form.hintAt(0, 0));
    pathHint.setName("serverConfigurationPathHint");
    body(form);
    if (selection != null) path.setText(selection.configuration().toString());
    bindControls();
    onDismiss(this::close);
    updateSelection();
    updateLoad();
  }

  private void configureServerList() {
    servers.setName("serverConfigurationServers");
    servers.getAccessibleContext().setAccessibleName("Servers");
    servers.setVisibleRowCount(1);
    ListRows.install(servers, server -> new ListRows.Cell(server.name(), null));
    details.setName("serverConfigurationDetails");
    details.getAccessibleContext().setAccessibleName("Selected server details");
    // A message grows and shrinks as it is set; the window fits what is there once it has settled.
    for (var text : new Prose[] {details, status, saved}) {
      text.getDocument()
          .addDocumentListener(
              new DocumentListener() {
                public void insertUpdate(DocumentEvent e) {
                  SwingUtilities.invokeLater(ServerConfigurationPanel.this::fit);
                }

                public void removeUpdate(DocumentEvent e) {
                  SwingUtilities.invokeLater(ServerConfigurationPanel.this::fit);
                }

                public void changedUpdate(DocumentEvent e) {
                  SwingUtilities.invokeLater(ServerConfigurationPanel.this::fit);
                }
              });
    }
  }

  private void bindControls() {
    path.getDocument()
        .addDocumentListener(
            new DocumentListener() {
              public void insertUpdate(DocumentEvent e) {
                invalidateSelection();
              }

              public void removeUpdate(DocumentEvent e) {
                invalidateSelection();
              }

              public void changedUpdate(DocumentEvent e) {
                invalidateSelection();
              }
            });
    browse.addActionListener(e ->
        FilePickers.file(this, "Choose servers file", "Open servers file", null, "json")
            .ifPresent(selected -> path.setText(selected.toString())));
    load.addActionListener(e -> load());
    path.addActionListener(e -> {
      if (load.isEnabled()) load();
      else if (path.getText().isBlank()) browse.doClick();
    });
    servers.addListSelectionListener(e -> updateSelection());
    remember.addActionListener(e -> remember());
    addServer.addActionListener(e -> edit(ServerEditPanel.Mode.ADD_SERVER));
    editServer.addActionListener(e -> edit(ServerEditPanel.Mode.EDIT_SERVER));
    addSite.addActionListener(e -> edit(addMode()));
  }

  private boolean isCurrent(long request) {
    return !closed && request == generation;
  }

  private void invalidateSelection() {
    if (closed || saving || updatingPath) return;
    generation++;
    if (worker != null) worker.cancel(true);
    worker = null;
    loadedPath = null;
    model.clear();
    clearLoadProblem();
    updateLoad();
    updateSelection();
    status.setText(
        path.getText().isBlank()
            ? "Choose a servers file to get started."
            : "Load the file to see its servers.");
  }

  @Override
  public @Nullable JButton defaultButton() {
    if (remember == null || load == null) return super.defaultButton();
    return remember.isEnabled() && remember.isVisible()
        ? remember
        : load.isEnabled()
            ? load
            : path.getText().isBlank() && browse.isEnabled() ? browse : closeButton();
  }

  private void refreshDefault() {
    if (getRootPane() != null) getRootPane().setDefaultButton(defaultButton());
  }

  private void updateLoad() {
    var value = path.getText();
    String reason = value.isBlank() ? "Choose a servers file." : null;
    if (reason == null) {
      try {
        if (!Path.of(value).isAbsolute()) reason = "Enter an absolute file path.";
      } catch (InvalidPathException invalid) {
        reason = "Enter a valid file path.";
      }
    }
    var invalidPath = reason != null && !value.isBlank();
    LocalCommandPanel.inputHint(pathHint, path, invalidPath ? reason : null, invalidPath);
    path.setToolTipText(value.isBlank() ? null : value);
    blocked(load, reason);
    refreshDefault();
  }

  private void showSaved(@Nullable Path file, @Nullable String server) {
    saved.setVisible(file != null);
    if (file == null) return;
    saved.setText("Saved: " + file.getFileName() + " (" + server + ")");
    String reference = "Saved server " + server + " in " + file;
    saved.setToolTipText(reference);
    saved.getAccessibleContext().setAccessibleName(reference);
  }

  private static void blocked(JButton button, @Nullable String reason) {
    Buttons.block(button, reason);
  }

  /// Starts what puts right the trouble a command form had with its servers file, for `site`.
  ///
  /// A form with no file at all adds its first server to `servers.json` in `folder`, Studio's
  /// configuration folder. Nothing here ever makes a servers file in the site: the file holds keys,
  /// and a site folder is what people share.
  void recover(ServerInputs.Recovery request, Path site, @Nullable Path folder) {
    if (closed || saving) return;
    var configuration = request.configuration();
    // A file that can't be read, or that lists no server for the site, is a file that was named.
    switch (request.trouble()) {
      case UNREADABLE -> inspect(Objects.requireNonNull(configuration));
      case NOT_LISTED -> recover(Objects.requireNonNull(configuration), site, addMode());
      case NO_FILE, FILE_GONE, SERVER_GONE, IN_SITE -> {
        if (configuration == null) addServer(null, site, folder);
        else placeThenAddServer(configuration, site, folder);
      }
    }
  }

  /// A request is not trusted to have left out a file in the site: one is never added to. Where the
  /// file is has to be read from the disk, which is done off the event thread.
  private void placeThenAddServer(Path asked, Path site, @Nullable Path folder) {
    long request = ++generation;
    if (worker != null) worker.cancel(true);
    worker =
        new SwingWorker<Boolean, Void>() {
          protected Boolean doInBackground() {
            return ServerFileLocation.inSite(site, asked);
          }

          protected void done() {
            if (!isCurrent(request)) return;
            worker = null;
            boolean inside;
            try {
              inside = get();
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
              return;
            } catch (ExecutionException | CancellationException e) {
              // Not known to be outside the site, so it is not added to.
              inside = true;
            }
            addServer(inside ? null : asked, site, folder);
          }
        };
    worker.execute();
  }

  private void addServer(@Nullable Path configuration, Path site, @Nullable Path folder) {
    if (configuration == null && folder != null) configuration = folder.resolve("servers.json");
    if (configuration != null) recover(configuration, site, ServerEditPanel.Mode.ADD_SERVER);
    else status.setText("Choose a servers file to add the server to.");
  }

  /// The chosen file is in a site, where this window reads and makes none.
  private static final class SiteRefusal extends Exception {
    private static final long serialVersionUID = 1L;

    SiteRefusal(String message) {
      super(message);
    }
  }

  /// The paths and permission to create are fixed before the worker reads any file.
  private record LoadRequest(
      Path selected, @Nullable Path openSite, @Nullable Path siteToList, boolean readAsNew) {
    Loaded read(Reader reader) throws IOException, ServerConfiguration.ReadException, SiteRefusal {
      // All entry paths meet here. Refuse on either site's behalf before resolving or opening.
      var refusal = ServerFileLocation.refusal(openSite, selected, true);
      if (refusal == null) refusal = ServerFileLocation.refusal(siteToList, selected, true);
      if (refusal != null) throw new SiteRefusal(refusal);
      // Keep the reader's diagnostic for a missing file when creation was not requested.
      if (!readAsNew && !Files.exists(selected)) reader.read(selected);
      var realPath =
          readAsNew && !Files.exists(selected)
              ? Objects.requireNonNull(selected.getParent())
                  .toRealPath()
                  .resolve(selected.getFileName())
              : selected.toRealPath();
      var configuration =
          readAsNew ? ServersFile.openOrNew(realPath).configuration() : reader.read(realPath);
      return new Loaded(realPath, configuration);
    }
  }

  /// Loads `configuration` and starts the change, listing `site` in it. Adding a server may make
  /// the file, and reads the one that is there when there is one, so its servers are kept.
  private void recover(Path configuration, Path site, ServerEditPanel.Mode mode) {
    path.setText(configuration.toString());
    siteToList = site;
    newFilePath = mode == ServerEditPanel.Mode.ADD_SERVER ? configuration : null;
    load(mode);
  }

  /// Loads `configuration`, so a file a command form could not read shows why here.
  void inspect(Path configuration) {
    if (closed || saving) return;
    path.setText(configuration.toString());
    load();
  }

  private void load() {
    load(null);
  }

  private void load(ServerEditPanel.@Nullable Mode recoveryMode) {
    var previousServer = servers.getSelectedValue();
    Path previousPath = loadedPath;
    invalidateSelection();
    final Path selected;
    try {
      selected = Path.of(path.getText());
      if (!selected.isAbsolute()) throw new IllegalArgumentException();
    } catch (RuntimeException e) {
      status.setText("Choose an absolute configuration file path.");
      return;
    }
    String previousName =
        previousPath != null && previousPath.equals(selected) && previousServer != null
            ? previousServer.name()
            : null;
    long request = ++generation;
    blocked(load, "Wait for the configuration to load.");
    refreshDefault();
    status.setText("Loading local configuration…");
    var source = new LoadRequest(selected, openSite, siteToList, selected.equals(newFilePath));
    worker =
        new SwingWorker<Loaded, Void>() {
          protected Loaded doInBackground() throws Exception {
            return source.read(reader);
          }

          protected void done() {
            finishLoad(this, request, previousName, recoveryMode);
          }
        };
    worker.execute();
  }

  private void finishLoad(
      SwingWorker<Loaded, Void> reading,
      long request,
      @Nullable String previousName,
      ServerEditPanel.@Nullable Mode recoveryMode) {
    if (!isCurrent(request)) return;
    worker = null;
    updateLoad();
    try {
      showLoaded(reading.get(), previousName, recoveryMode);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      status.setText(
          "Loading interrupted. Previous configuration is not current; reload to select a server.");
    } catch (ExecutionException e) {
      // A worker's failure always wraps what its body threw.
      var cause = Objects.requireNonNull(e.getCause());
      // A location refusal happens before any read, so a retry would repeat it.
      if (cause instanceof SiteRefusal) status.setText(cause.getMessage());
      else showReadFailure("Studio couldn’t load the servers file.", cause);
    } catch (CancellationException e) {
      status.setText(
          "Loading cancelled. Previous configuration is not current; reload to select a server.");
    }
  }

  private void showLoaded(
      Loaded loaded, @Nullable String previousName, ServerEditPanel.@Nullable Mode recoveryMode) {
    loadedPath = loaded.path();
    updatingPath = true;
    try {
      path.setText(loadedPath.toString());
    } finally {
      updatingPath = false;
    }
    path.setToolTipText(loadedPath.toString());
    // Populate the model before revealing the list and its actions.
    var entries = loaded.configuration().servers();
    entries.forEach(model::addElement);
    if (previousName != null) {
      for (int index = 0; index < model.size(); index++) {
        if (model.get(index).name().equals(previousName)) {
          servers.setSelectedIndex(index);
          break;
        }
      }
    }
    updateSelection();
    if (recoveryMode != null) {
      continueRecovery(recoveryMode);
      return;
    }
    var adopted = adopt(entries);
    status.setText(loadedStatus(previousName));
    // Keep the load status until the site has answered the offer.
    if (adopted != null) {
      offer(
          adopted,
          outcome ->
              outcome == SiteServerChoice.Outcome.USED
                  ? (world ? "This world now uses " : "This site now uses ")
                      + adopted.name()
                      + ". Open the command again to continue."
                  : null);
    }
    if (!model.isEmpty() && dialog() != null && dialog().isFocused())
      servers.requestFocusInWindow();
  }

  private void continueRecovery(ServerEditPanel.Mode mode) {
    if (model.isEmpty() || mode == ServerEditPanel.Mode.ADD_SERVER) {
      edit(ServerEditPanel.Mode.ADD_SERVER);
      return;
    }
    status.setText(
        world
            ? "Select a server, then choose Add world."
            : "Select a server, then choose Add site.");
    if (model.size() == 1) servers.setSelectedIndex(0);
    servers.requestFocusInWindow();
  }

  private String loadedStatus(@Nullable String previousName) {
    if (previousName != null && servers.getSelectedValue() == null)
      return "The previously selected server is no longer in this configuration. Select another server.";
    if (model.isEmpty()) return "No servers in this file. Add a server to get started.";
    if (previousName != null)
      return "Selection restored from the reloaded configuration. Server readiness is not checked.";
    return store == null
        ? "Loaded for inspection only. Preferences are unavailable."
        : world
            ? "Select a server to use with this world."
            : "Select a server to use with this site.";
  }

  private void updateSelection() {
    var server = servers.getSelectedValue();
    details.setText(
        server == null
            ? ""
            : "Name: "
                + server.name()
                + "\nPort: "
                + server.port()
                + "\nSandbox: "
                + (server.sandbox() ? "Yes" : "No")
                + "\nSites:\n"
                + String.join("\n", server.sites()));
    details.setCaretPosition(0);
    detailsRow.setVisible(server != null);
    remember.setVisible(server != null && store != null);
    blocked(
        remember,
        closed || saving
            ? "Wait for the selection to finish saving."
            : store == null
                ? "Preferences are unavailable."
                : server == null ? "Select a server first." : null);
    updateEditButtons();
    refreshDefault();
    fit();
  }

  private void updateEditButtons() {
    boolean loaded = loadedPath != null;
    listRow.setVisible(loaded && !model.isEmpty());
    servers.setVisibleRowCount(Math.max(1, Math.min(SERVER_ROWS, model.size())));
    editing.setVisible(loaded);
    editServer.setVisible(!model.isEmpty());
    addSite.setVisible(!model.isEmpty());
    String fileReason =
        closed || saving
            ? "Wait for the selection to finish saving."
            : !loaded ? "Load a configuration file first." : null;
    String serverReason =
        fileReason != null
            ? fileReason
            : servers.getSelectedValue() == null ? "Select a server first." : null;
    blocked(addServer, fileReason);
    blocked(editServer, serverReason);
    blocked(addSite, serverReason);
  }

  /// Starts adding or editing an entry of the loaded file, as the commands of the Server menu do.
  /// The file is read again first, so the change is planned against what is on disk now.
  void edit(ServerEditPanel.Mode mode) {
    if (closed || saving) return;
    var server = servers.getSelectedValue();
    if (!readyToEdit(mode, server)) return;
    ServersFile file;
    try {
      file = fileForEdit(mode);
    } catch (ServerConfiguration.ReadException e) {
      showReadFailure("Studio couldn’t open the servers file for editing.", e);
      return;
    }
    var current = server == null ? null : fresh(file, server.name());
    if (server != null && current == null) {
      status.setText("That server is no longer in the file. Reload it.");
      return;
    }
    editor =
        editForm.edit(
            this,
            file,
            mode,
            current,
            // A site is listed only when there is one, which listingSite asks first.
            listingSite(mode) ? Objects.requireNonNull(siteToList).toString() : null,
            () -> reloadAfterEdit(mode, file, current));
  }

  private boolean readyToEdit(ServerEditPanel.Mode mode, @Nullable Server server) {
    if (loadedPath == null) {
      status.setText("Load a configuration file first.");
      path.requestFocusInWindow();
      return false;
    }
    if (mode != ServerEditPanel.Mode.ADD_SERVER && server == null) {
      status.setText("Select a server first.");
      servers.requestFocusInWindow();
      return false;
    }
    if (editor != null && editor.isDisplayable()) {
      editor.toFront();
      return false;
    }
    return true;
  }

  private ServersFile fileForEdit(ServerEditPanel.Mode mode)
      throws ServerConfiguration.ReadException {
    // readyToEdit has refused an edit without a loaded file.
    var loaded = Objects.requireNonNull(loadedPath);
    return mode == ServerEditPanel.Mode.ADD_SERVER && loaded.equals(newFilePath)
        ? ServersFile.openOrNew(loaded)
        : ServersFile.open(loaded);
  }

  private boolean listingSite(ServerEditPanel.Mode mode) {
    return siteToList != null && mode != ServerEditPanel.Mode.EDIT_SERVER;
  }

  private void reloadAfterEdit(
      ServerEditPanel.Mode mode, ServersFile file, @Nullable Server current) {
    status.setText("The configuration was changed. Reloading it.");
    // Only a confirmed change a command form asked for may supply a new server to the site.
    if (listingSite(mode)) {
      // Adding a site starts from a selected server that the file still has.
      adopting =
          Adopting.afterEdit(
              file, mode.addsFolder() ? Objects.requireNonNull(current).name() : null);
    }
    load();
  }

  /// A recovery edit is consumed on reload, even if its server is gone or cannot be offered.
  private @Nullable Server adopt(List<Server> entries) {
    var change = adopting;
    adopting = null;
    if (change == null) return null;
    var found = change.findIn(entries);
    if (found == null) return null;
    servers.setSelectedValue(found, true);
    return offered(found) ? found : null;
  }

  private void showReadFailure(String headline, Throwable failure) {
    String reason =
        failure instanceof ServerConfiguration.ReadException unreadable
            ? ServerStep.explainReadFailure(unreadable.reason())
            : "";
    status.setText(reason.isEmpty() ? headline : headline + " " + reason);
    load.setText("Retry");
    DetailSlot.show(loadDetails, "serverConfigurationReadDetails", failure.toString());
    fit();
  }

  private void clearLoadProblem() {
    load.setText("Load");
    DetailSlot.show(loadDetails, "serverConfigurationReadDetails", null);
  }

  // The selected row may be older than the file just read; the form edits what is on disk.
  private static @Nullable Server fresh(ServersFile file, String name) {
    return file.configuration().servers().stream()
        .filter(candidate -> candidate.name().equals(name))
        .findFirst()
        .orElse(null);
  }

  /// The panel inside a dialog that [#show] made.
  static ServerConfigurationPanel of(JDialog dialog) {
    return (ServerConfigurationPanel) dialog.getContentPane();
  }

  private void remember() {
    var server = servers.getSelectedValue();
    if (closed || saving || store == null || loadedPath == null || server == null) return;
    Path selectedPath = loadedPath;
    String name = server.name();
    long request = ++generation;
    saving = true;
    path.setEnabled(false);
    browse.setEnabled(false);
    blocked(load, "Wait for the selection to finish saving.");
    servers.setEnabled(false);
    updateSelection();
    status.setText("Saving selection…");
    worker =
        new SwingWorker<Void, Void>() {
          protected Void doInBackground() throws IOException {
            store.save(selectedPath, name);
            return null;
          }

          protected void done() {
            finishRemember(this, request, selectedPath, server);
          }
        };
    worker.execute();
  }

  private void finishRemember(
      SwingWorker<Void, Void> save, long request, Path selectedPath, Server server) {
    if (!isCurrent(request)) return;
    worker = null;
    saving = false;
    path.setEnabled(true);
    browse.setEnabled(true);
    updateLoad();
    servers.setEnabled(true);
    try {
      save.get();
      showSaved(selectedPath, server.name());
      offerSavedServer(selectedPath, server);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      status.setText("Saving interrupted. The saved reference may need to be checked again.");
    } catch (ExecutionException | CancellationException e) {
      status.setText("Studio couldn’t save the selection. The previous saved reference remains.");
    }
    updateSelection();
  }

  private void offerSavedServer(Path selectedPath, Server server) {
    String name = server.name();
    String isDefault = name + " is now the default for sites that remember no server.";
    if (siteServer == null) {
      status.setText("Selection remembered. Server readiness is not checked.");
    } else if (!selectedPath.equals(loadedPath) || !offered(server)) {
      status.setText(
          isDefault
              + (world
                  ? " This world’s server is unchanged, because "
                  : " This site’s server is unchanged, because ")
              + name
              + (world
                  ? " does not list it. Choose Add world to use it here."
                  : " does not list it. Choose Add site to use it here."));
    } else {
      // Saving the default precedes the site's own check of the file.
      status.setText(
          isDefault + (world ? " Checking it for this world…" : " Checking it for this site…"));
      offer(server, outcome -> siteUseStatus(outcome, selectedPath, name, isDefault));
    }
  }

  private @Nullable String siteUseStatus(
      SiteServerChoice.Outcome outcome, Path selectedPath, String name, String isDefault) {
    return switch (outcome) {
      case USED ->
          (world ? "This world now uses " : "This site now uses ")
              + name
              + ". It is also the default for sites that remember no server."
              + " Server readiness is not checked.";
      case IN_SITE ->
          isDefault
              + (world
                  ? " This world’s server is unchanged, because "
                  : " This site’s server is unchanged, because ")
              + selectedPath
              + (world
                  ? " is in this world’s folder. A servers file holds keys and must not be in a world folder."
                  : " is in this site’s folder. A servers file holds keys and must not be in a site folder.");
      case NOT_KEPT ->
          isDefault
              + (world
                  ? " This world’s server is unchanged, because Studio’s"
                  : " This site’s server is unchanged, because Studio’s")
              + " preferences are unavailable.";
      case NOT_CHECKED ->
          isDefault
              + (world
                  ? " This world’s server is unchanged, because Studio couldn’t"
                  : " This site’s server is unchanged, because Studio couldn’t")
              + " check where "
              + selectedPath
              + " is. Choose Use this server to try again.";
      // The later offer says what became of it.
      case REPLACED -> null;
    };
  }

  public void close() {
    if (closed) return;
    closed = true;
    generation++;
    if (worker != null) worker.cancel(true);
    load.setEnabled(false);
    remember.setEnabled(false);
  }
}
