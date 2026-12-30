package org.assemblyengine.studio.workspace.setup;

import java.awt.Component;
import java.nio.file.Path;
import java.util.function.Consumer;
import javax.swing.JDialog;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.contracts.ServerConfiguration;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.workspace.command.ServerChoices;
import org.assemblyengine.studio.workspace.command.ServerInputs;
import org.assemblyengine.studio.workspace.command.SiteServerChoice;
import org.assemblyengine.studio.workspace.site.CommandBindings;
import org.assemblyengine.studio.workspace.site.CommandWindows;
import org.jspecify.annotations.Nullable;

/// The Servers window of one open site, the commands that open it, and the server chosen in it for
/// the site.
///
/// The window is open at most once for the site and closes with it. A server chosen there with Use
/// this server becomes the site's only once [SiteServerChoice] has checked where its file is, and
/// the site's saved files are read again only then.
public final class ServerCommands {
  private final DemoSite site;
  private final boolean sample;
  private final @Nullable StudioPreferences preferences;
  private final SiteServerChoice choice;
  private final CommandWindows.Slot<JDialog> window;
  private final Component parent;
  private final ActionContext actions;
  private final Runnable serverUsed;

  /// Each part is one thing the Servers window needs or changes.
  ///
  /// @param sample whether this is the sample, whose recorded preview has no servers
  /// @param preferences where Studio keeps its servers files, or null when it keeps none
  /// @param window the site's one Servers window, closed with the site
  /// @param parent what the window opens over
  /// @param actions runs a command as the menus do, and says why one can't run
  /// @param serverUsed runs after the site takes a server, whose saved files then read differently
  public ServerCommands(
      DemoSite site,
      boolean sample,
      @Nullable StudioPreferences preferences,
      SiteServerChoice choice,
      CommandWindows.Slot<JDialog> window,
      Component parent,
      ActionContext actions,
      Runnable serverUsed) {
    this.site = site;
    this.sample = sample;
    this.preferences = preferences;
    this.choice = choice;
    this.window = window;
    this.parent = parent;
    this.actions = actions;
    this.serverUsed = serverUsed;
  }

  public void bind(CommandBindings commands) {
    commands.bind(
        "server.servers",
        this::open,
        () -> sample ? "Server settings require a local site." : null);
    bindEditor(commands, "servers.add-server", ServerEditPanel.Mode.ADD_SERVER);
    bindEditor(commands, "servers.edit-server", ServerEditPanel.Mode.EDIT_SERVER);
    bindEditor(
        commands,
        "servers.add-site",
        site.world().isPresent() ? ServerEditPanel.Mode.ADD_WORLD : ServerEditPanel.Mode.ADD_SITE);
  }

  private void bindEditor(CommandBindings commands, String id, ServerEditPanel.Mode mode) {
    commands.bind(
        id,
        () -> {
          var servers = open();
          if (servers != null) ServerConfigurationPanel.of(servers).edit(mode);
        },
        () -> site.isDemo() ? "Changing servers.json requires a local site." : null);
  }

  private @Nullable JDialog open() {
    return window.show(
        () ->
            ServerConfigurationPanel.show(
                parent, preferences, site.root(), site.world().isPresent(), this::use),
        dialog -> {});
  }

  /// Opens the Servers window on what a command form could not use. The form offers choosing
  /// another file itself, so this is only reached to add a server, add the site or see why a file
  /// does not read.
  public void recover(ServerInputs.Recovery request) {
    // Seeing why a file does not read changes nothing, so it needs no more than the window does.
    var action =
        request.trouble() == ServerChoices.Trouble.UNREADABLE
            ? "server.servers"
            : "servers.add-server";
    if (actions.unavailableReason(action) != null) return;
    actions.run("server.servers");
    var servers = window.window();
    if (servers == null) return;
    ServerConfigurationPanel.of(servers)
        .recover(request, site.root(), preferences == null ? null : preferences.directory());
  }

  /// "Use this server" in the Servers window is an explicit choice for the site that is open, so
  /// the site's command forms start with it from now on. The window is answered once the choice has
  /// been checked and taken, and says nothing of it before.
  ///
  /// @param file a file the Servers window has loaded, which it does only for one outside this site
  void use(
      Path file, ServerConfiguration.Server server, Consumer<SiteServerChoice.Outcome> answer) {
    choice.use(
        file,
        server.name(),
        new SiteState.ServerFacts(server.sandbox(), server.port()),
        outcome -> {
          if (outcome == SiteServerChoice.Outcome.USED) serverUsed.run();
          answer.accept(outcome);
        });
  }
}
