package org.assemblyengine.studio.lsp;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.json.Json;

/// The stored snapshot and registry dump a language service compiles against, as `ae/setContext`
/// accepted them.
///
/// @param generation how many accepted changes the service has counted
/// @param snapshot the selected snapshot or manifest, or null while none is selected
/// @param registry the selected registry dump, or null while none is selected
public record LanguageContext(long generation, Input snapshot, Input registry) {
  /// One selected stored file.
  ///
  /// @param selector the digest the service resolved the selection to
  /// @param origin `command_line`, `initialization` or `client`
  public record Input(String selector, String origin) {}

  /// What a request does with one input: the service's contract tells absent, null and a string
  /// apart, so the three outcomes are named instead of encoded in a nullable argument.
  public sealed interface Change {
    /// Leaves the input as it is.
    Change KEEP = new Keep();

    /// Clears the input.
    Change CLEAR = new Clear();

    /// Selects the stored file named by a digest or a unique prefix of one.
    static Change select(String selector) {
      return new Select(selector);
    }
  }

  private record Keep() implements Change {}

  private record Clear() implements Change {}

  private record Select(String selector) implements Change {}

  /// The `ae/setContext` parameters for a pair of changes.
  static Map<String, Object> params(Change snapshot, Change registry) {
    var params = new LinkedHashMap<String, Object>();
    put(params, "snapshot", snapshot);
    put(params, "registry", registry);
    if (params.isEmpty()) throw new IllegalArgumentException("Choose a snapshot or a registry");
    return params;
  }

  private static void put(Map<String, Object> params, String name, Change change) {
    if (change instanceof Clear) params.put(name, null);
    else if (change instanceof Select select) params.put(name, select.selector());
  }

  /// Reads an `ae/setContext` result, refusing anything the contract does not give.
  static LanguageContext parse(Object value) {
    var root = Json.object(value);
    if (!(root.get("generation") instanceof Long generation) || generation < 0)
      throw malformedResult("The engine sent an invalid world snapshot revision");
    return new LanguageContext(
        generation, input(root.get("snapshot")), input(root.get("registry")));
  }

  private static Input input(Object value) {
    if (value == null) return null;
    var input = Json.object(value);
    if (!(input.get("selector") instanceof String selector)
        || !(input.get("origin") instanceof String origin))
      throw malformedResult("The engine sent invalid saved world inputs");
    return new Input(selector, origin);
  }

  private static java.io.UncheckedIOException malformedResult(String detail) {
    return new java.io.UncheckedIOException(
        new LiveLanguageServer.RequestFailure(
            "Studio couldn’t use the selected world snapshot or block list.", detail));
  }

  /// The changes that select the same files again, for a service that has started anew.
  List<Change> reselect() {
    return List.of(
        snapshot == null ? Change.KEEP : Change.select(snapshot.selector()),
        registry == null ? Change.KEEP : Change.select(registry.selector()));
  }

  /// Whether no stored file is selected.
  public boolean empty() {
    return snapshot == null && registry == null;
  }
}
