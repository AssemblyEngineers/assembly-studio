package org.assemblyengine.studio.workspace;

import java.io.IOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;

/// A stand-in engine for what Studio asks about kits and the elements that use them: which compile
/// has answered, which elements need a solve, and each element's member reply. A test sets the
/// fields on the event thread.
final class FakeDesignEngine {
  final Path root;
  LanguageServer.State state = LanguageServer.State.READY;
  long connection = 1;

  /// The compile that answers for the open text, or empty while one is on its way.
  OptionalLong answered = OptionalLong.of(1);

  final List<LanguageServer.Element> elements = new ArrayList<>();
  private final Map<Integer, Map<String, Object>> members = new LinkedHashMap<>();
  private final List<LanguageServer.Diagnostic> diagnostics = new ArrayList<>();

  /// What the client has sent of a file, which stands for an edit to it.
  final Map<Path, String> sent = new LinkedHashMap<>();

  /// How many member requests it has had.
  int asked;

  /// Elements no solve was ever accepted for, whose findings call them absent rather than stale.
  final Set<String> neverSolved = new HashSet<>();

  boolean refusing;

  /// How many member replies are still given at once while the rest are held.
  private int passing;

  private boolean holding;
  private final List<Runnable> held = new ArrayList<>();
  private final LanguageServer server = proxy();

  private FakeDesignEngine(Path root) {
    this.root = root;
  }

  /// A site with these kits under `data/kits`, a locked library `parts` with a kit `plain`, and no
  /// element yet. A default the engine reports always names a library's file.
  static FakeDesignEngine at(Path directory, String... kits) throws IOException {
    var folder = Files.createDirectories(directory.resolve("data/kits"));
    for (var kit : kits) Files.writeString(folder.resolve(kit + ".aekit"), "kit " + kit + "\n");
    var digest = "b".repeat(64);
    var library =
        Files.createDirectories(directory.resolve(".ae/libraries/" + digest + "/data/kits"));
    Files.writeString(library.resolve("plain.aekit"), "kit plain\n");
    Files.writeString(
        directory.resolve("ae.lock"), "{\"libraries\":{\"parts\":\"sha256:" + digest + "\"}}");
    return new FakeDesignEngine(directory.toRealPath());
  }

  LanguageServer server() {
    return server;
  }

  Path kit(String name) {
    return root.resolve("data/kits/" + name + ".aekit");
  }

  /// The locked library's kit.
  Path libraryKit() {
    return root.resolve(".ae/libraries/" + "b".repeat(64) + "/data/kits/plain.aekit");
  }

  /// An element with one `kit` setting, written as `written`, or taking `fallback` when null.
  void element(String name, String written, String fallback) {
    var member = member("kit", "DATA_FILE");
    if (written != null) {
      member.put("value", written);
      member.put("range", range());
    }
    if (fallback != null) member.put("default", fallback);
    element(name, member);
  }

  /// An element whose one `layers` setting is a list of rows, each naming a kit or none.
  void layered(String name, List<Map<String, Object>> rows) {
    var field = new LinkedHashMap<String, Object>();
    field.put("name", "kit");
    field.put("type", "DATA_FILE");
    field.put("presence", "optional");
    field.put("words", null);
    var member = member("layers", "RECORDS");
    member.put("fields", List.of(field));
    member.put("value", rows);
    member.put("range", range());
    element(name, member);
  }

  /// As [#element(String, String, String)] with no default, in the design file `design`.
  void elementIn(String design, String name, String written) {
    element(name, written, null);
    var made = elements.removeLast();
    elements.add(
        new LanguageServer.Element(
            made.name(), made.kind(), "example", design, made.first(), made.last(), null, 0, 20));
  }

  private void element(String name, Map<String, Object> member) {
    int line = elements.size();
    elements.add(
        new LanguageServer.Element(name, "panel", "example", "panels.ae", line, line, null, 0, 20));
    members.put(
        line,
        Map.of(
            "compile",
            1L,
            "snapshot",
            "a".repeat(64),
            "stale",
            false,
            "versions",
            Map.of(),
            "element",
            Map.of("name", name, "kind", "panel", "component", "example"),
            "members",
            List.of(member)));
  }

  private static Map<String, Object> member(String name, String type) {
    var member = new LinkedHashMap<String, Object>();
    member.put("name", name);
    member.put("type", type);
    member.put("presence", "optional");
    member.put("words", null);
    member.put("fields", null);
    member.put("value", null);
    member.put("range", null);
    return member;
  }

  private static Map<String, Object> range() {
    var position = Map.of("line", 0L, "character", 0L);
    return Map.of("start", position, "end", position);
  }

  /// The next complete answer: compile `compile`, with these elements to solve.
  void answer(long compile, String... solves) {
    answered = OptionalLong.of(compile);
    diagnostics.clear();
    for (var name : solves) {
      var cause = neverSolved.contains(name) ? "absent" : "stale";
      var message = "The solved data for " + name + " is " + cause + ".";
      diagnostics.add(
          new LanguageServer.Diagnostic(
              "panels.ae",
              0,
              0,
              1,
              3,
              "AE3005",
              null,
              cause,
              message,
              null,
              "",
              "",
              name,
              true,
              "pending",
              null,
              null));
    }
  }

  /// A complete answer for a design with an error in `file`. The pinned engine calls nothing to
  /// solve under one, so `solves` is for an answer that does all the same.
  void broken(long compile, String file, String... solves) {
    failed(compile, file, "AE1001", solves);
  }

  /// A complete answer with one error of `code` in `file`, and these elements to solve.
  void failed(long compile, String file, String code, String... solves) {
    answer(compile, solves);
    diagnostics.add(
        new LanguageServer.Diagnostic(
            file,
            0,
            0,
            1,
            1,
            code,
            null,
            null,
            "Refused.",
            null,
            "",
            "",
            null,
            true,
            null,
            null,
            null));
  }

  /// Holds each member reply from now on until [#release].
  void hold() {
    holdAfter(0);
  }

  /// As [#hold], but the next `replies` are still given at once.
  void holdAfter(int replies) {
    passing = replies;
    holding = true;
  }

  void release() {
    holding = false;
    var due = List.copyOf(held);
    held.clear();
    due.forEach(Runnable::run);
  }

  /// Lets every reply already given, and what it queued on the event thread, run.
  static void settle() throws Exception {
    for (int turn = 0; turn < 20; turn++) SwingUtilities.invokeAndWait(() -> {});
  }

  private CompletableFuture<Object> reply(Map<?, ?> params) {
    asked++;
    if (refusing) return CompletableFuture.failedFuture(new IllegalStateException("refused"));
    var line = (Number) ((Map<?, ?>) params.get("start")).get("line");
    var reply = new CompletableFuture<Object>();
    Runnable give = () -> reply.complete(members.get(line.intValue()));
    if (!holding || passing-- > 0) give.run();
    else held.add(give);
    return reply;
  }

  private int toSolve() {
    return (int) diagnostics.stream().filter(finding -> "AE3005".equals(finding.code())).count();
  }

  private LanguageServer proxy() {
    var fallback = new UnavailableLanguageServer();
    return (LanguageServer)
        Proxy.newProxyInstance(
            LanguageServer.class.getClassLoader(),
            new Class<?>[] {LanguageServer.class},
            (proxy, method, args) ->
                switch (method.getName()) {
                  case "state" -> state;
                  case "connectionGeneration" -> connection;
                  case "answeredCompile" -> answered;
                  case "elements" -> List.copyOf(elements);
                  case "diagnostics" -> List.copyOf(diagnostics);
                  case "pendingSolveCount" -> OptionalInt.of(toSolve());
                  case "buffer" -> Optional.ofNullable(sent.get((Path) args[0]));
                  case "backgroundRequest" -> reply((Map<?, ?>) args[1]);
                  default ->
                      method.isDefault()
                          ? InvocationHandler.invokeDefault(proxy, method, args)
                          : method.invoke(fallback, args);
                });
  }
}
