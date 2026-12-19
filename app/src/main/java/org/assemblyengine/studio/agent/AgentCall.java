package org.assemblyengine.studio.agent;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/// What a permission request asks for, read once for [AgentGate] and [AgentGrant].
///
/// Everything here comes from the fields the agent reported. Paths are the agent's own words, not
/// the site-relative forms [AgentToolText#files] gives a person: those fold `..` away before links
/// are followed, which could make a path that leaves the site look as if it stays in.
public final class AgentCall {
  /// One path the call names.
  ///
  /// @param text the path as the agent wrote it
  /// @param real where it really is, or empty when it is a web address, was cut, or leads nowhere
  ///   Studio can follow
  /// @param url whether it is a web address, such as the page an agent that reads a page names
  public record Place(String text, Optional<Path> real, boolean url) {}

  private final AgentToolText.Kind kind;
  private final List<Place> files;
  private final AgentCommand command;
  private final String host;
  private final boolean widePattern;

  private AgentCall(
      AgentToolText.Kind kind,
      List<Place> files,
      AgentCommand command,
      String host,
      boolean widePattern) {
    this.kind = kind;
    this.files = List.copyOf(files);
    this.command = command;
    this.host = host;
    this.widePattern = widePattern;
  }

  /// Reads what `call`, the fields of the request's tool call merged with what the agent said of it
  /// before, asks for.
  static AgentCall of(boolean network, AgentFields call, Path site) {
    var kind = network ? AgentToolText.Kind.NETWORK : AgentToolText.kind(call);
    var places = new ArrayList<Place>();
    for (var said : AgentToolText.files(call, null)) {
      var url = !said.isCut() && AgentPaths.url(said.raw());
      var real = said.isCut() || url ? Optional.<Path>empty() : AgentPaths.real(said.raw(), site);
      places.add(new Place(said.raw(), real, url));
    }
    var command = AgentCommand.of(call).orElse(null);
    return new AgentCall(kind, places, command, host(kind, call, places), wide(kind, call));
  }

  private static String host(AgentToolText.Kind kind, AgentFields call, List<Place> places) {
    var named =
        switch (kind) {
          case NETWORK -> AgentToolText.given(call, "host").flatMap(h -> hostOf(h, true));
          case FETCH -> AgentToolText.given(call, "url").flatMap(u -> hostOf(u, false));
          case READ ->
              places.size() == 1 && places.getFirst().url()
                  ? hostOf(AgentSaid.of(places.getFirst().text()), false)
                  : Optional.<String>empty();
          default -> Optional.<String>empty();
        };
    return named.orElse(null);
  }

  private static Optional<String> hostOf(AgentSaid said, boolean withPort) {
    if (said.isCut()) return Optional.empty();
    return withPort ? AgentPaths.hostWithPort(said.raw()) : AgentPaths.host(said.raw());
  }

  /// Whether a search names a pattern that reaches outside the folder it is run in: one that is a
  /// path from the root, or that climbs out with `..`.
  private static boolean wide(AgentToolText.Kind kind, AgentFields call) {
    if (kind != AgentToolText.Kind.SEARCH) return false;
    for (var key : List.of("pattern", "glob")) {
      var said = AgentToolText.given(call, key);
      if (said.isEmpty()) continue;
      var text = said.get().raw();
      if (said.get().isCut() || text.startsWith("/") || text.startsWith("~")) return true;
      for (var part : text.split("[/\\\\]")) if (part.equals("..")) return true;
    }
    return false;
  }

  public AgentToolText.Kind kind() {
    return kind;
  }

  /// The paths the call names, in the agent's words.
  public List<Place> files() {
    return files;
  }

  /// The command the call reports, or null when it reports none.
  AgentCommand command() {
    return command;
  }

  /// The host a fetch or connection names, in lower case, or null when there is none Studio can
  /// show.
  public String host() {
    return host;
  }

  /// Whether the call is a search whose pattern reaches outside the site.
  boolean widePattern() {
    return widePattern;
  }
}
