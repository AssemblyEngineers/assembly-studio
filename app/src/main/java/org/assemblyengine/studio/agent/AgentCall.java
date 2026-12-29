package org.assemblyengine.studio.agent;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// What a permission request asks for, read once for [AgentGate] and [AgentGrant].
///
/// Everything here comes from the fields the agent reported. Paths are the agent's own words, not
/// the site-relative forms [AgentToolText#files] gives a person: those fold `..` away before links
/// are followed, which could make a path that leaves the site look as if it stays in.
public final class AgentCall {
  /// One path the call names.
  ///
  /// A path is inside the site only when it is inside by both readings Studio makes of it: where it
  /// really is, with links followed as the system does, and where it is with `..` folded away
  /// first, as Node and Bun do. A path with `~` or `$` in it is never inside: a shell reads it as a
  /// place that is not in the site.
  ///
  /// @param text the path as the agent wrote it
  /// @param real where it really is, or empty when it is a web address, was cut, names a home
  ///   folder or a variable, or leads nowhere Studio can follow
  /// @param lexical where it is with `..` folded away before links are followed, or empty for the
  ///   same reasons as `real`
  /// @param reach every place the path may lead, for the check against servers files
  /// @param inside whether the path is inside the site by both readings
  /// @param url whether it is a web address, such as the page an agent that reads a page names
  public record Place(
      String text,
      Optional<Path> real,
      Optional<Path> lexical,
      List<Path> reach,
      boolean inside,
      boolean url) {}

  /// The keys of a search's input that are a pattern or a path Studio reads, so their values are
  /// not strays. A pattern is checked by [#wide], and the paths are the call's files.
  private static final Set<String> KNOWN =
      Set.of("pattern", "glob", "query", "file_path", "path", "notebook_path");

  private final AgentToolText.Kind kind;
  private final List<Place> files;
  private final @Nullable AgentCommand command;
  private final @Nullable String host;
  private final boolean widePattern;
  private final boolean whole;
  private final boolean strayPath;

  private AgentCall(
      AgentToolText.Kind kind,
      List<Place> files,
      @Nullable AgentCommand command,
      @Nullable String host,
      boolean widePattern,
      boolean whole,
      boolean strayPath) {
    this.kind = kind;
    this.files = List.copyOf(files);
    this.command = command;
    this.host = host;
    this.widePattern = widePattern;
    this.whole = whole;
    this.strayPath = strayPath;
  }

  /// Reads what `call`, the fields of the request's tool call merged with what the agent said of it
  /// before, asks for.
  static AgentCall of(boolean network, AgentFields call, AgentPolicy policy) {
    var kind = network ? AgentToolText.Kind.NETWORK : AgentToolText.kind(call);
    var places = new ArrayList<Place>();
    for (var said : AgentToolText.files(call, null)) places.add(place(said, policy));
    var command = AgentCommand.of(call).orElse(null);
    return new AgentCall(
        kind,
        places,
        command,
        host(kind, call, places),
        wide(kind, call),
        call.whole(),
        kind == AgentToolText.Kind.SEARCH && strayPath(AgentToolText.input(call)));
  }

  private static Place place(AgentSaid said, AgentPolicy policy) {
    var text = said.raw();
    if (said.isCut())
      return new Place(text, Optional.empty(), Optional.empty(), List.of(), false, false);
    if (AgentPaths.url(text))
      return new Place(text, Optional.empty(), Optional.empty(), List.of(), false, true);
    var reach = AgentPaths.reach(text, policy);
    if (AgentPaths.shellWord(text))
      return new Place(text, Optional.empty(), Optional.empty(), reach, false, false);
    var real = AgentPaths.real(text, policy.site());
    var lexical = AgentPaths.lexical(text, policy.site());
    return new Place(text, real, lexical, reach, inside(real, lexical, policy), false);
  }

  private static boolean inside(Optional<Path> real, Optional<Path> lexical, AgentPolicy policy) {
    if (real.isEmpty() || lexical.isEmpty()) return false;
    // The site as the policy names it may be reached through a link, so the folded path may be
    // written from either.
    return real.get().startsWith(AgentPaths.realSite(policy))
        && (lexical.get().startsWith(AgentPaths.realSite(policy))
            || lexical.get().startsWith(policy.site()));
  }

  /// Whether a search names, under a key Studio does not know for a path, a value that looks like
  /// one: it holds a `/` or a `\`, starts with `~` or `.`, or was cut. Values under the keys of a
  /// pattern or of a path Studio reads are judged elsewhere. A stray value may be the folder the
  /// search runs in, so the search is asked about rather than taken to be in the site.
  private static boolean strayPath(Map<?, ?> input) {
    for (var entry : input.entrySet()) {
      var key = String.valueOf(entry.getKey());
      if (KNOWN.contains(key)) continue;
      if (looksLikePath(entry.getValue())) return true;
    }
    return false;
  }

  private static boolean looksLikePath(Object value) {
    if (value instanceof AgentSaid said)
      return said.isCut()
          || said.raw().contains("/")
          || said.raw().contains("\\")
          || said.raw().startsWith("~")
          || said.raw().startsWith(".");
    if (value instanceof Map<?, ?> map)
      return map.values().stream().anyMatch(AgentCall::looksLikePath);
    if (value instanceof List<?> items) return items.stream().anyMatch(AgentCall::looksLikePath);
    return value instanceof AgentFields.Cut;
  }

  private static @Nullable String host(
      AgentToolText.Kind kind, AgentFields call, List<Place> places) {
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
  @Nullable AgentCommand command() {
    return command;
  }

  /// The host a fetch or connection names, in lower case, or null when there is none Studio can
  /// show.
  public @Nullable String host() {
    return host;
  }

  /// Whether the call is a search whose pattern reaches outside the site.
  boolean widePattern() {
    return widePattern;
  }

  /// Whether Studio read the whole call: nothing that says what it asks was cut or left out.
  boolean whole() {
    return whole;
  }

  /// Whether the call is a search with a value that looks like a path under a key Studio does not
  /// read as one.
  boolean strayPath() {
    return strayPath;
  }
}
