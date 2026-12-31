package org.assemblyengine.studio.kits;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Pattern;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.ServeRefusal;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;

/// A stand-in for the engine's kit requests, over a format small enough to read in a test:
///
/// ```
/// # a comment
/// stone=s wood=w ~tie=t
/// [wall]
/// left |s.| right
/// ```
///
/// The first line that is not a comment names the paints and their letters, a brace after `~`, and
/// a paint without `=` has no letter. Each section is a name in brackets and then its rows, the
/// cells between bars, with `.` for none. A line that starts with `!` is a finding. A role `name`
/// has the block `fake:name`, and a brace has four blocks named for its slopes. Painting replaces
/// only the letters between the bars, one edit for each row it changes, and counts lines as the
/// engine does. A paint that needs a letter gets the first of the alphabet that is free, which is
/// not the engine's rule: what the engine gives is tested against the engine.
///
/// Like the engine Studio is pinned to, it does not know how the blocks of a section connect until
/// [#connects] teaches it. It has then checked the design and keeps the compile `compile-1`, until
/// [#checking] or [#compiled] says otherwise.
public final class FakeKitEngine {
  private static final Pattern LINE_END = Pattern.compile("\r\n|\n|\r");

  private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
  private final List<Runnable> held = new ArrayList<>();
  private final List<Map<String, Object>> paints = new CopyOnWriteArrayList<>();
  private final List<String> saves = new CopyOnWriteArrayList<>();
  private final List<String> documents = new CopyOnWriteArrayList<>();
  private final LanguageServer server = proxy();
  private volatile LanguageServer.State state = LanguageServer.State.READY;
  private volatile long generation = 1;
  private volatile List<LanguageServer.Diagnostic> diagnostics = List.of();
  private volatile ServeRefusal refusal;
  private volatile String fault = "";
  private final Map<String, Error> unreadable = new ConcurrentHashMap<>();
  private final Map<String, Error> unaskable = new ConcurrentHashMap<>();
  private final List<String> unasked = new CopyOnWriteArrayList<>();
  private final Set<String> unknown = ConcurrentHashMap.newKeySet();
  private final Map<String, Map<String, String>> written = new ConcurrentHashMap<>();
  private volatile boolean holding;
  private volatile boolean paintsSomethingElse;
  private volatile boolean reletters;
  private volatile long bay = 1;
  private volatile List<Map<String, Object>> surfaces = List.of();
  private final List<Map<String, Object>> sections = new CopyOnWriteArrayList<>();
  private volatile ServeRefusal sectionRefusal =
      new ServeRefusal(-32601, "Method not found", Map.of());
  // The compile it answers from and the one Studio has heard of, each null for none.
  private volatile String compile = "compile-1";
  private volatile String heard = "compile-1";
  private volatile boolean checked = true;
  private volatile LanguageContext context;
  private volatile boolean cutShort;

  public LanguageServer server() {
    return server;
  }

  /// Each document opened and closed, as `openDocument data/kits/wall.aekit`.
  public List<String> documents() {
    return documents;
  }

  /// The parameters of each paint asked.
  public List<Map<String, Object>> paints() {
    return paints;
  }

  /// The parameters of each section asked about.
  public List<Map<String, Object>> sections() {
    return sections;
  }

  /// Answers for how a section connects from now on: every block is the one the kit names, with the
  /// property `joined` while there is a compile and as the kit writes it while there is none.
  public void connects() {
    sectionRefusal = null;
  }

  /// Has not finished its first check, and tells whoever listens.
  public void checking() {
    checked = false;
    compile = null;
    heard = null;
    listeners.forEach(Runnable::run);
  }

  /// Finishes a check that keeps the compile `snapshot`, or none when null, and tells whoever
  /// listens.
  public void compiled(String snapshot) {
    checked = true;
    compile = snapshot;
    heard = snapshot;
    listeners.forEach(Runnable::run);
  }

  /// Finishes a check whose compile Studio hears of as `snapshot` and connects nothing from, as one
  /// without a block list, and tells whoever listens.
  public void compiledWithoutLists(String snapshot) {
    checked = true;
    compile = null;
    heard = snapshot;
    listeners.forEach(Runnable::run);
  }

  /// Answers from the compile `snapshot` before Studio has heard of it.
  public void compiledUnheard(String snapshot) {
    compile = snapshot;
  }

  /// Has a world snapshot and the block list `list` chosen, and tells whoever listens. None is
  /// chosen until then.
  public void chooses(String list) {
    context =
        new LanguageContext(
            1,
            new LanguageContext.Input("0".repeat(64), "client"),
            new LanguageContext.Input(list, "client"));
    listeners.forEach(Runnable::run);
  }

  /// Leaves these blocks as the kit writes them from now on, as the engine does for a block that
  /// the list of its compile lacks.
  public void doesNotKnow(String... blocks) {
    unknown.addAll(List.of(blocks));
  }

  void surfaces(List<Map<String, Object>> surfaces) {
    this.surfaces = List.copyOf(surfaces);
  }

  /// Has the kit write `properties` for the paint `name` from now on.
  public void writes(String name, Map<String, String> properties) {
    written.put("fake:" + name, properties);
  }

  /// Answers for how a section connects with one row too few from now on.
  public void answerShort() {
    cutShort = true;
  }

  /// Refuses every question about a section with `error`.
  public void refuseSections(ServeRefusal error) {
    sectionRefusal = error;
  }

  /// Answers `method` from now on with a reply that throws `error` once Studio reads it, as reading
  /// a large one can run out of memory.
  public void unreadable(String method, Error error) {
    unreadable.put(method, error);
  }

  /// Throws `error` as Studio asks `method` from now on, as encoding a large request can run out of
  /// memory.
  public void cannotAsk(String method, Error error) {
    unaskable.put(method, error);
  }

  /// How often Studio tried to ask what [#cannotAsk] would not take.
  public int couldNotAsk(String method) {
    return Collections.frequency(unasked, method);
  }

  /// Takes requests of `method` again.
  public void canAsk(String method) {
    unaskable.remove(method);
  }

  /// The texts whose save was reported.
  public List<String> saves() {
    return saves;
  }

  /// Changes the state, as a stop or a start does, and tells whoever listens.
  public void state(LanguageServer.State next) {
    if (next == LanguageServer.State.READY && state != next) generation++;
    state = next;
    listeners.forEach(Runnable::run);
  }

  public void diagnostics(List<LanguageServer.Diagnostic> listed) {
    diagnostics = List.copyOf(listed);
  }

  /// Finds the fault `message` in every kit from now on, whatever its text. A test can so have a
  /// finding without writing the file, which Studio follows and would read again.
  public void findsFault(String message) {
    fault = "\n! " + message;
  }

  /// Refuses every paint with `error`.
  public void refusePaints(ServeRefusal error) {
    refusal = error;
  }

  /// Makes every paint leave the text as it was, so it reads back unpainted.
  public void paintSomethingElse() {
    paintsSomethingElse = true;
  }

  /// Makes every paint also change the last letter of the first line, which no cell need use.
  public void reletterPaints() {
    reletters = true;
  }

  /// How many cells one repeat of each section takes.
  public void bay(long cells) {
    bay = cells;
  }

  /// How many listeners still hear of changes.
  public int listening() {
    return listeners.size();
  }

  /// Keeps each reply from now until [#release].
  public void hold() {
    holding = true;
  }

  /// How many replies wait for [#release].
  public synchronized int waiting() {
    return held.size();
  }

  public synchronized void release() {
    holding = false;
    var waiting = List.copyOf(held);
    held.clear();
    waiting.forEach(Runnable::run);
  }

  /// Releases the reply asked first and keeps holding the rest.
  public synchronized void releaseOne() {
    held.removeFirst().run();
  }

  /// Drops the held replies, as an engine that hung on them would, and answers from now on.
  public synchronized void forget() {
    holding = false;
    held.clear();
  }

  /// Takes a new connection with no other state between that Studio hears of.
  public void restart() {
    generation++;
    listeners.forEach(Runnable::run);
  }

  /// Releases the held replies with the one asked last first, so an older answer arrives late.
  public synchronized void releaseNewestFirst() {
    holding = false;
    var waiting = List.copyOf(held).reversed();
    held.clear();
    waiting.forEach(Runnable::run);
  }

  private synchronized CompletableFuture<Object> reply(Object value, Throwable failure) {
    var reply = new CompletableFuture<>();
    Runnable answer =
        () -> {
          if (failure == null) reply.complete(value);
          else reply.completeExceptionally(failure);
        };
    if (holding) held.add(answer);
    else answer.run();
    return reply;
  }

  @SuppressWarnings("unchecked")
  private CompletableFuture<Object> answer(String method, Map<String, Object> params) {
    var refused = unaskable.get(method);
    if (refused != null) {
      unasked.add(method);
      throw refused;
    }
    var error = unreadable.get(method);
    if (error != null) return reply(unreadable(error), null);
    return switch (method) {
      case "ae/workspace/kit" -> reply(read(params.get("text") + fault), null);
      case "ae/workspace/paint" -> {
        var text = (String) params.get("text");
        paints.add(params);
        yield refusal != null
            ? reply(null, refusal)
            : reply(paint(text, (List<Map<String, Object>>) params.get("sections")), null);
      }
      case "ae/workspace/section" -> {
        sections.add(params);
        yield sectionRefusal != null
            ? reply(null, sectionRefusal)
            : reply(joined((String) params.get("text"), (String) params.get("section")), null);
      }
      default -> CompletableFuture.failedFuture(new UnsupportedOperationException(method));
    };
  }

  private static Map<String, Object> unreadable(Error error) {
    return new AbstractMap<>() {
      @Override
      public Set<Map.Entry<String, Object>> entrySet() {
        throw error;
      }
    };
  }

  private Map<String, Object> joined(String text, String section) {
    var sheet = sheet(text);
    var names = new LinkedHashMap<Character, String>();
    sheet.letters().forEach((name, letter) -> names.put(letter.charAt(0), name));
    var from = compile;
    var rows = new ArrayList<>();
    for (var line : sheet.rows().get(section)) {
      var row = new ArrayList<>();
      for (var letter : sheet.cells(line).toCharArray())
        row.add(names.containsKey(letter) ? answered("fake:" + names.get(letter), from) : null);
      rows.add(row);
    }
    var result = new LinkedHashMap<String, Object>();
    result.put("snapshot", from);
    result.put("rows", cutShort ? rows.subList(1, rows.size()) : rows);
    return result;
  }

  /// The block as written, joined too when the compile `from` knows it.
  private Map<String, Object> answered(String id, String from) {
    var properties = new LinkedHashMap<String, String>(written.getOrDefault(id, Map.of()));
    if (from != null && !unknown.contains(id)) properties.put("joined", "true");
    return Map.of("block", id, "properties", properties);
  }

  private record Sheet(
      List<String> roles,
      List<String> braces,
      Map<String, String> letters,
      Map<String, List<Integer>> rows,
      List<String> lines,
      List<Integer> naming) {
    String cells(int line) {
      var row = lines.get(line);
      return row.substring(row.indexOf('|') + 1, row.lastIndexOf('|'));
    }
  }

  private static Sheet sheet(String text) {
    var sheet =
        new Sheet(
            new ArrayList<>(),
            new ArrayList<>(),
            new LinkedHashMap<>(),
            new LinkedHashMap<>(),
            List.of(LINE_END.split(text, -1)),
            new ArrayList<>());
    List<Integer> section = null;
    boolean named = false;
    for (int line = 0; line < sheet.lines().size(); line++) {
      var content = sheet.lines().get(line);
      if (content.isEmpty() || content.startsWith("#") || content.startsWith("!")) continue;
      if (content.startsWith("[")) {
        section = new ArrayList<>();
        sheet.rows().put(content.substring(1, content.indexOf(']')), section);
      } else if (!named) {
        named = true;
        sheet.naming().add(line);
        for (var word : content.split(" ")) {
          var parts = word.split("=");
          var brace = parts[0].startsWith("~");
          var name = brace ? parts[0].substring(1) : parts[0];
          // A letter written later names a paint that is already listed.
          if (!sheet.roles().contains(name) && !sheet.braces().contains(name))
            (brace ? sheet.braces() : sheet.roles()).add(name);
          if (parts.length > 1) sheet.letters().put(name, parts[1]);
        }
      } else if (section != null) section.add(line);
    }
    return sheet;
  }

  private Map<String, Object> read(String text) {
    var sheet = sheet(text);
    var findings = new ArrayList<>();
    for (int line = 0; line < sheet.lines().size(); line++) {
      var content = sheet.lines().get(line);
      if (!content.startsWith("!")) continue;
      var at = Map.of("line", (long) line, "character", 0L);
      findings.add(
          Map.of(
              "code", "AE9999",
              "cause", "fixture",
              "name", "Fixture finding",
              "message", content.substring(1).strip(),
              "range", Map.of("start", at, "end", at)));
    }
    var result = new LinkedHashMap<String, Object>();
    result.put("findings", findings);
    result.put("kit", findings.isEmpty() ? kit(sheet) : null);
    return result;
  }

  private Map<String, Object> kit(Sheet sheet) {
    var names = new LinkedHashMap<Character, String>();
    sheet.letters().forEach((name, letter) -> names.put(letter.charAt(0), name));
    var sections = new ArrayList<>();
    sheet
        .rows()
        .forEach((name, lines) -> {
          var cells = new ArrayList<>();
          for (var line : lines) {
            var row = new ArrayList<>();
            for (var letter : sheet.cells(line).toCharArray()) row.add(names.get(letter));
            cells.add(row);
          }
          sections.add(
              Map.of(
                  "name",
                  name,
                  "at",
                  List.of(0L, 0L),
                  "bay",
                  bay,
                  "width",
                  (long) sheet.cells(lines.getFirst()).length(),
                  "height",
                  (long) lines.size(),
                  "cells",
                  cells));
        });
    var legend = new ArrayList<>();
    sheet
        .letters()
        .forEach((paint, letter) -> legend.add(Map.of("letter", letter, "paint", paint)));
    var result = new LinkedHashMap<String, Object>();
    result.put(
        "roles",
        sheet.roles().stream().map(name -> Map.of("name", name, "block", block(name))).toList());
    result.put("braces", sheet.braces().stream().map(this::brace).toList());
    result.put("legend", legend);
    result.put("sections", sections);
    if (!surfaces.isEmpty()) result.put("surfaces", surfaces);
    return result;
  }

  private Map<String, Object> block(String id) {
    return Map.of("id", "fake:" + id, "properties", written.getOrDefault("fake:" + id, Map.of()));
  }

  private Map<String, Object> brace(String name) {
    return Map.of(
        "name", name,
        "flat", block(name + "_flat"),
        "gentle", block(name + "_gentle"),
        "diagonal", block(name + "_diagonal"),
        "steep", block(name + "_steep"));
  }

  @SuppressWarnings("unchecked")
  private Map<String, Object> paint(String text, List<Map<String, Object>> sections) {
    var sheet = sheet(text);
    var edits = new ArrayList<Map<String, Object>>();
    var given = paintsSomethingElse ? null : give(sheet, sections);
    if (given != null) edits.add(given);
    if (reletters) edits.add(reletter(sheet));
    for (var section : sections) {
      var lines = sheet.rows().get((String) section.get("name"));
      var rows = (List<List<String>>) section.get("cells");
      for (int index = 0; index < lines.size(); index++) {
        var letters = new StringBuilder();
        for (var cell : rows.get(index))
          letters.append(cell == null ? "." : sheet.letters().get(cell));
        int line = lines.get(index);
        if (paintsSomethingElse || letters.toString().equals(sheet.cells(line))) continue;
        long start = sheet.lines().get(line).indexOf('|') + 1;
        edits.add(
            Map.of(
                "range",
                    Map.of(
                        "start", Map.of("line", (long) line, "character", start),
                        "end", Map.of("line", (long) line, "character", start + letters.length())),
                "newText", letters.toString()));
      }
    }
    return Map.of("edits", edits);
  }

  private static Map<String, Object> reletter(Sheet sheet) {
    long line = sheet.naming().getFirst();
    long end = sheet.lines().get((int) line).length();
    return Map.of(
        "range",
        Map.of(
            "start", Map.of("line", line, "character", end - 1),
            "end", Map.of("line", line, "character", end)),
        "newText",
        "q");
  }

  /// Gives a letter to each painted paint that has none, and the edit that writes them, or null
  /// when no paint needs one.
  @SuppressWarnings("unchecked")
  private static Map<String, Object> give(Sheet sheet, List<Map<String, Object>> sections) {
    var words = new StringBuilder();
    for (var section : sections)
      for (var row : (List<List<String>>) section.get("cells"))
        for (var cell : row) {
          if (cell == null || sheet.letters().containsKey(cell)) continue;
          var letter = "a";
          while (sheet.letters().containsValue(letter))
            letter = String.valueOf((char) (letter.charAt(0) + 1));
          sheet.letters().put(cell, letter);
          words.append(' ').append(cell).append('=').append(letter);
        }
    if (words.isEmpty()) return null;
    long line = sheet.naming().getFirst();
    long end = sheet.lines().get((int) line).length();
    var at = Map.of("line", line, "character", end);
    return Map.of("range", Map.of("start", at, "end", at), "newText", words.toString());
  }

  @SuppressWarnings("unchecked")
  private LanguageServer proxy() {
    var fallback = new UnavailableLanguageServer();
    return (LanguageServer)
        Proxy.newProxyInstance(
            LanguageServer.class.getClassLoader(),
            new Class<?>[] {LanguageServer.class},
            (proxy, method, args) ->
                switch (method.getName()) {
                  case "state" -> state;
                  case "connectionGeneration" -> generation;
                  case "diagnostics" -> diagnostics;
                  case "elementsSnapshot" -> Optional.ofNullable(heard);
                  case "completedDesignCheck" ->
                      checked
                          ? Optional.of(new LanguageServer.DesignCheck(1, heard != null))
                          : Optional.empty();
                  case "context", "chosenContext" -> Optional.ofNullable(context);
                  case "onChange" -> listen((Runnable) args[0]);
                  case "openDocument", "closeDocument" -> {
                    documents.add(method.getName() + " " + args[0]);
                    yield null;
                  }
                  case "publishDocumentSave" -> {
                    saves.add((String) args[1]);
                    yield null;
                  }
                  case "request" ->
                      args.length == 2
                          ? answer((String) args[0], (Map<String, Object>) args[1])
                          : InvocationHandler.invokeDefault(proxy, method, args);
                  default ->
                      method.isDefault()
                          ? InvocationHandler.invokeDefault(proxy, method, args)
                          : method.invoke(fallback, args);
                });
  }

  private Runnable listen(Runnable listener) {
    listeners.add(listener);
    return () -> listeners.remove(listener);
  }

  /// A site with no extension and no lock, holding one kit at `data/kits/wall.aekit`.
  public static void writeSite(Path root, String kit) throws java.io.IOException {
    java.nio.file.Files.createDirectories(root.resolve("data/kits"));
    java.nio.file.Files.writeString(
        root.resolve("site.ae"),
        """
        site kit_yard {
          language = 1
          dimension = "minecraft:overworld"
          bounds = { min = [0, 0, 0] max = [15, 15, 15] }
        }
        """);
    java.nio.file.Files.writeString(root.resolve("data/kits/wall.aekit"), kit);
  }
}
