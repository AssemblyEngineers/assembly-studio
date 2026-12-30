package org.assemblyengine.studio.workspace.command;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.contracts.ServerConfiguration;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.jspecify.annotations.Nullable;

/// The candidate servers for one site. The remembered destination has priority. If it goes missing,
/// leave the command unselected until the builder chooses a replacement.
///
/// @param configuration the servers file, or the path a remembered one had when it is gone and its
///   folder is not, or null when there is none
/// @param problem why there is nothing to choose from, or null when there is
/// @param notice what the person should know before choosing, such as that the remembered server
///   left the file or is no longer a sandbox, or null. A form with a notice waits for the person
///   and never opens straight onto a review.
/// @param facts what the file says of each matching server, for the site to remember
public record ServerChoices(
    @Nullable Path configuration,
    List<String> matching,
    String preferred,
    @Nullable Problem problem,
    @Nullable String notice,
    Map<String, SiteState.ServerFacts> facts) {
  public ServerChoices {
    matching = List.copyOf(matching);
    facts = Map.copyOf(facts);
  }

  ServerChoices(
      @Nullable Path configuration,
      List<String> matching,
      String preferred,
      @Nullable Problem problem) {
    this(configuration, matching, preferred, problem, null, Map.of());
  }

  /// Why a form has no servers file and server to offer, which decides what it offers instead.
  public enum Trouble {
    /// The site remembers no file and none is in a place Studio looks.
    NO_FILE,
    /// The site remembers a file that is no longer there.
    FILE_GONE,
    /// The file is there and cannot be read as a servers file.
    UNREADABLE,
    /// The file no longer has the server the site remembers.
    SERVER_GONE,
    /// The file has no server that lists the site.
    NOT_LISTED,
    /// The file is in the site's folder, where Studio never reads or makes one.
    IN_SITE
  }

  private static ServerChoices inSiteChoices(String refusal) {
    // No path is kept: nothing may be read from it, added to it or made in its place.
    return new ServerChoices(null, List.of(), "", new Problem(Trouble.IN_SITE, refusal));
  }

  record Problem(Trouble kind, String message) {}

  /// Compare the exact reviewed destination with the site's last choice on the disk worker.
  public static @Nullable String changedSince(
      @Nullable SiteState state, Path file, String name, SiteState.@Nullable ServerFacts now) {
    return state != null && remembers(state, file, name)
        ? changed(file, name, state.serverFacts(), now)
        : null;
  }

  static boolean remembers(@Nullable SiteState state, Path file, String name) {
    if (state == null || state.serversFile() == null || !name.equals(state.server())) return false;
    Path remembered = state.serversFile();
    try {
      remembered = remembered.toRealPath();
      file = file.toRealPath();
    } catch (IOException | RuntimeException gone) {
      // A file that cannot be resolved is compared by the path it was remembered under.
    }
    return remembered.equals(file);
  }

  /// Load on the disk worker. Global defaults are suitable only when the site has never selected a
  /// file. Losing a remembered file requires an explicit new choice.
  public static ServerChoices initial(
      Path site, @Nullable StudioPreferences preferences, @Nullable SiteState state) {
    state = state == null ? SiteState.empty() : state;
    if (state.serversFile() != null) {
      return remembered(site, state.serversFile(), state.server(), state.serverFacts());
    }
    var selection = preferences == null ? null : preferences.serverSelection().orElse(null);
    if (selection != null && Files.isRegularFile(selection.configuration())) {
      return fromFile(site, selection.configuration(), state.server(), selection.serverName());
    }
    if (preferences != null) {
      var shared = preferences.directory().resolve("servers.json");
      if (Files.isRegularFile(shared)) return fromFile(site, shared, state.server(), null);
    }
    // Never the site folder: a servers file holds keys, and a site is what people share.
    return noFile();
  }

  private static ServerChoices noFile() {
    return new ServerChoices(
        null, List.of(), "", new Problem(Trouble.NO_FILE, "No servers file found."));
  }

  private static ServerChoices remembered(
      Path site, Path file, @Nullable String server, SiteState.@Nullable ServerFacts known) {
    // A site that remembers a file in its own folder has none Studio will use.
    var refusal = ServerFileLocation.refusal(site, file, false);
    if (refusal != null) return inSiteChoices(refusal);
    if (!Files.isRegularFile(file)) {
      // A new file can take the old one's place only while its folder is still there.
      var parent = file.getParent();
      return new ServerChoices(
          parent != null && Files.isDirectory(parent) ? file : null,
          List.of(),
          "",
          new Problem(Trouble.FILE_GONE, "This site’s servers file is no longer at " + file + "."));
    }
    List<ServerConfiguration.Server> servers;
    try {
      file = file.toRealPath();
      servers = ServerConfiguration.read(file).servers();
    } catch (IOException | ServerConfiguration.ReadException | RuntimeException unreadable) {
      return unreadable(file);
    }
    var matching = matching(site, servers);
    if (server != null && servers.stream().noneMatch(entry -> entry.name().equals(server))) {
      var gone = "The server " + server + " is no longer in " + file + ".";
      if (matching.isEmpty()) {
        return new ServerChoices(file, List.of(), "", new Problem(Trouble.SERVER_GONE, gone));
      }
      // Other servers in the file list the site, so one can be picked here. None is picked for
      // the person: which server a command reaches is theirs to say.
      return new ServerChoices(
          file,
          matching,
          "",
          null,
          gone + " Choose a server that lists this site, or choose another servers file.",
          facts(site, servers));
    }
    // The remembered server is still in the file. When it no longer lists the site, another
    // server that does is offered and not chosen: a different server is the person's choice.
    var preferred =
        server == null
            ? matching.size() == 1 ? matching.getFirst() : ""
            : matching.contains(server) ? server : "";
    return new ServerChoices(
        file,
        matching,
        preferred,
        matching.isEmpty() ? notListed(file) : null,
        matching.isEmpty() ? null : changed(file, server, known, servers),
        facts(site, servers));
  }

  /// A replaced file can send an unchanged server name to a different destination.
  private static @Nullable String changed(
      Path file,
      @Nullable String server,
      SiteState.@Nullable ServerFacts known,
      List<ServerConfiguration.Server> now) {
    if (server == null) return null;
    var entry = now.stream().filter(e -> e.name().equals(server)).findFirst().orElse(null);
    if (entry == null) return null;
    return changed(file, server, known, new SiteState.ServerFacts(entry.sandbox(), entry.port()));
  }

  private static @Nullable String changed(
      Path file,
      String server,
      SiteState.@Nullable ServerFacts known,
      SiteState.@Nullable ServerFacts entry) {
    if (known == null || entry == null) return null;
    var changes = new ArrayList<String>();
    if (known.sandbox() && !entry.sandbox()) changes.add("is no longer marked as a sandbox");
    if (!known.sandbox() && entry.sandbox()) changes.add("is now marked as a sandbox");
    if (known.port() != entry.port()) {
      changes.add("is now on port " + entry.port() + ", not " + known.port());
    }
    if (changes.isEmpty()) return null;
    return "Since this site last used it, the server "
        + server
        + " "
        + String.join(" and ", changes)
        + " in "
        + file
        + ". Check that it is still the server you mean before you run a command.";
  }

  static ServerChoices fromFile(
      Path site, Path configuration, @Nullable String remembered, @Nullable String global) {
    var refusal = ServerFileLocation.refusal(site, configuration, false);
    if (refusal != null) return inSiteChoices(refusal);
    if (!Files.isRegularFile(configuration)) {
      return noFile();
    }
    try {
      configuration = configuration.toRealPath();
      var servers = ServerConfiguration.read(configuration).servers();
      var matching = matching(site, servers);
      var preferred =
          remembered != null && matching.contains(remembered)
              ? remembered
              : global != null && matching.contains(global)
                  ? global
                  : matching.size() == 1 ? matching.getFirst() : "";
      return new ServerChoices(
          configuration,
          matching,
          preferred,
          matching.isEmpty() ? notListed(configuration) : null,
          null,
          facts(site, servers));
    } catch (IOException | ServerConfiguration.ReadException | RuntimeException unreadable) {
      return unreadable(configuration);
    }
  }

  /// Whether the server's entry lists the site, which the Engine requires before it reaches it.
  public static boolean lists(Path site, ServerConfiguration.Server server) {
    var folder = site.toAbsolutePath().normalize();
    return server.sites().stream()
        .anyMatch(path -> Path.of(path).toAbsolutePath().normalize().equals(folder));
  }

  private static List<String> matching(Path site, List<ServerConfiguration.Server> servers) {
    return servers.stream()
        .filter(server -> lists(site, server))
        .map(ServerConfiguration.Server::name)
        .sorted()
        .toList();
  }

  private static Map<String, SiteState.ServerFacts> facts(
      Path site, List<ServerConfiguration.Server> servers) {
    var facts = new LinkedHashMap<String, SiteState.ServerFacts>();
    for (var server : servers) {
      if (lists(site, server)) {
        facts.put(server.name(), new SiteState.ServerFacts(server.sandbox(), server.port()));
      }
    }
    return facts;
  }

  private static Problem notListed(Path file) {
    return new Problem(Trouble.NOT_LISTED, "No server in " + file + " lists this site.");
  }

  private static ServerChoices unreadable(Path file) {
    return new ServerChoices(
        file,
        List.of(),
        "",
        new Problem(Trouble.UNREADABLE, "Studio couldn’t read the servers file " + file + "."));
  }
}
