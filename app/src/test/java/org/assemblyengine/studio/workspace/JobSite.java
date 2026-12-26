package org.assemblyengine.studio.workspace;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import org.assemblyengine.studio.demo.RecordedServe;
import org.assemblyengine.studio.serve.ServeChannel;

/// A site that a composed job result of `demo/serve/job.jsonl` applies to, and a channel that
/// answers with those recordings. The recordings name the site `file:///site/`, so the channel
/// replaces that with the folder of the site a test built.
public final class JobSite {
  private static final Path ROOT = Path.of(System.getProperty("studio.root", "."));

  /// The job whose result holds a rename and a text edit for a file that is not open, with one stop
  /// in its report.
  public static final String DONE =
      "532fe18c511afb50cc99885ca038653dff14c7d5a4f20466c73f8ecc211d1713";

  /// The job that stopped, so its result has no edit.
  static final String STOPPED = "f4e3003355fe2b9feef34a93c1b02dcfae9ba9a1d5c689708e409220dd5ec537";

  /// The job that is done but whose edit the Engine refused, as the file changed since it started.
  static final String REFUSED = "61856ecfe060f65aea6e9646b01c33041a456e76e383018e84ad5437052416d0";

  /// The job whose edit is for the open text of its file, with version 1.
  static final String OPEN_FILE =
      "3f5a0b8c2d9e41766b0c8a1d5e7f92a4c1b3d6e8f0a2c4e6b8d0f1a3c5e7b9d2";

  public static final String SOLUTION = ".ae/jobs/" + DONE + "/solution";
  public static final String DATA = "data/solved/crossing.solution";
  public static final org.assemblyengine.studio.serve.JobClient.Binding BINDING =
      new org.assemblyengine.studio.serve.JobClient.Binding(
          "decks.ae", "crossing", java.util.Set.of("solution"));
  public static final byte[] BYTES = {1, 2, 3, 0, (byte) 0xff, 9};

  /// The recorded `designFingerprint` covers these exact bytes as printed by the engine.
  static final String BEFORE =
      """
      deck crossing {
        span = { min = [3, 5, 1] max = [8, 5, 6] }
        grade = 6
        lift = 0
        owner = "town:hall"
        mode = viaduct
        # Waiting for the solver.
        piers = [
          { at = 4 height = 1 style = plain }
        ]
        # The two ends.
        arms = [west_abut, east_abut]
      }
      """;

  private JobSite() {}

  /// Writes the site and the file the job left in its directory.
  public static Path create(Path directory) throws IOException {
    var site = Files.createDirectories(directory.resolve("gate")).toRealPath();
    Files.writeString(site.resolve("site.ae"), "site gate {\n  language = 1\n}\n");
    Files.writeString(site.resolve("decks.ae"), BEFORE, StandardCharsets.UTF_8);
    var job = site.resolve(SOLUTION);
    Files.createDirectories(job.getParent());
    Files.write(job, BYTES);
    return site;
  }

  /// What was asked of the channel.
  record Sent(String method, Map<String, Object> params) {}

  /// The recorded job replies for `site`, with a log of what was asked.
  ///
  /// @param discardFails answers `ae/job/discard` with a failure, as an Engine that is gone would
  public static Channel channel(Path site, boolean discardFails) {
    return new Channel(site, discardFails);
  }

  public static final class Channel implements ServeChannel {
    private final RecordedServe recorded = new RecordedServe(ROOT.resolve("demo/serve"));
    private final String site;
    private final boolean discardFails;
    private Object storeResult;
    private CompletableFuture<Object> discardResponse;
    private final CompletableFuture<Void> discardSent = new CompletableFuture<>();

    private LongSupplier connection = () -> 0;

    void follow(LongSupplier connection) {
      this.connection = connection;
    }

    @Override
    public long generation() {
      return connection.getAsLong();
    }

    void awaitDiscard() throws Exception {
      discardSent.get(10, java.util.concurrent.TimeUnit.SECONDS);
    }

    CompletableFuture<Object> deferDiscard() {
      discardResponse = new CompletableFuture<>();
      return discardResponse;
    }

    public String enableStore(Path site) throws Exception {
      return enableStore(
          site, Map.of("crossing/ground.bin", "ground".getBytes(StandardCharsets.UTF_8)));
    }

    public String enableStore(Path site, Map<String, byte[]> proposed) throws Exception {
      String root = "data/stores/org.example.solver";
      var storeRoot = site.resolve(root);
      var pairs = new java.util.TreeMap<String, String>();
      if (Files.isDirectory(storeRoot))
        try (var entries = Files.walk(storeRoot)) {
          for (var entry : entries.filter(path -> !path.equals(storeRoot)).toList()) {
            String path = storeRoot.relativize(entry).toString();
            if (Files.isDirectory(entry)) pairs.put(path + "/", null);
            else pairs.put(path, hash(Files.readAllBytes(entry)));
          }
        }
      String capture =
          org.assemblyengine.studio.json.Json.encode(
              pairs.entrySet().stream()
                  .map(e -> java.util.Arrays.asList(e.getKey(), e.getValue()))
                  .toList());
      var files = new ArrayList<Object>();
      var sources = new ArrayList<String>();
      sources.add(SOLUTION);
      for (var entry : new java.util.TreeMap<>(proposed).entrySet()) {
        String path = entry.getKey();
        var staged = site.resolve(SOLUTION).getParent().resolve("store").resolve(path);
        Files.createDirectories(staged.getParent());
        Files.write(staged, entry.getValue());
        sources.add(site.relativize(staged).toString());
        files.add(
            Map.of(
                "path",
                path,
                "oldUri",
                staged.toUri().toString(),
                "newUri",
                storeRoot.resolve(path).toUri().toString(),
                "fingerprint",
                hash(entry.getValue())));
      }
      var store =
          Map.of(
              "kind",
              "solverStore",
              "files",
              files,
              "directory",
              root,
              "fingerprint",
              hash(capture.getBytes(StandardCharsets.UTF_8)),
              "solutionFingerprint",
              hash(BYTES),
              "designFingerprint",
              hash(Files.readAllBytes(site.resolve("decks.ae"))));
      var reply =
          org.assemblyengine.studio.json.Json.object(
              here(recorded.request("ae/job/result", Map.of("job", DONE)).join()));
      var changes =
          org.assemblyengine.studio.json.Json.array(
              org.assemblyengine.studio.json.Json.object(reply.get("edit")).get("documentChanges"));
      if (Files.exists(site.resolve(DATA)))
        org.assemblyengine.studio.json.Json.object(changes.getFirst())
            .put("previousFingerprint", hash(Files.readAllBytes(site.resolve(DATA))));
      changes.add(1, store);
      reply.put("files", sources);
      storeResult = reply;
      return DATA;
    }

    /// Adds an edit of the solved element's design file to the finished job's offer, as a solve
    /// that proposes a design edit does.
    public void offerDesignEdit(Path site) throws Exception {
      offerDesignEdit(site, "\n");
    }

    /// The same, with `text` as what the edit puts at the start of the file.
    public void offerDesignEdit(Path site, String text) throws Exception {
      var version =
          org.assemblyengine.studio.json.Json.object(
                  org.assemblyengine.studio.json.Json.array(
                          org.assemblyengine.studio.json.Json.object(finishedResult().get("edit"))
                              .get("documentChanges"))
                      .getFirst())
              .get("version");
      var start = Map.of("line", 0L, "character", 0L);
      offerEdit(site.resolve("decks.ae"), version, start, start, text);
    }

    /// Adds an edit of a design file that no tab holds, which puts `block` in place of everything
    /// up to the end of line `last`, as a solve that changes a protection does.
    public void offerBlockEdit(Path design, long last, String block) throws Exception {
      var start = Map.of("line", 0L, "character", 0L);
      offerEdit(design, null, start, Map.of("line", last, "character", 1L), block);
    }

    private Map<String, Object> finishedResult() {
      return org.assemblyengine.studio.json.Json.object(
          here(recorded.request("ae/job/result", Map.of("job", DONE)).join()));
    }

    private void offerEdit(Path design, Object version, Map<?, ?> start, Map<?, ?> end, String text)
        throws Exception {
      var reply = finishedResult();
      var changes =
          org.assemblyengine.studio.json.Json.array(
              org.assemblyengine.studio.json.Json.object(reply.get("edit")).get("documentChanges"));
      var edit = new java.util.LinkedHashMap<String, Object>();
      edit.put("kind", "designFile");
      edit.put("uri", design.toUri().toString());
      edit.put("version", version);
      edit.put("fingerprint", hash(Files.readAllBytes(design)));
      edit.put(
          "edits", List.of(Map.of("range", Map.of("start", start, "end", end), "newText", text)));
      changes.add(edit);
      storeResult = reply;
    }

    /// Says that the offer made by [#offerDesignEdit] was made from its design open in a tab, which
    /// a fresh tab holds at version 1.
    public void madeFromOpenText() {
      var changes =
          org.assemblyengine.studio.json.Json.array(
              org.assemblyengine.studio.json.Json.object(
                      org.assemblyengine.studio.json.Json.object(storeResult).get("edit"))
                  .get("documentChanges"));
      for (var change : changes) {
        var values = org.assemblyengine.studio.json.Json.object(change);
        if (values.containsKey("version")) values.put("version", 1L);
      }
    }

    /// Makes the finished job's offer a survey's: two new data files and an edit that appends
    /// `block` to the element's design file.
    public void offerSurvey(Path site, Map<String, byte[]> proposed, String block)
        throws Exception {
      var reply =
          org.assemblyengine.studio.json.Json.object(
              here(recorded.request("ae/job/result", Map.of("job", DONE)).join()));
      var changes =
          org.assemblyengine.studio.json.Json.array(
              org.assemblyengine.studio.json.Json.object(reply.get("edit")).get("documentChanges"));
      changes.clear();
      var sources = new ArrayList<String>();
      int index = 0;
      for (var entry : new java.util.TreeMap<>(proposed).entrySet()) {
        var target = site.resolve(entry.getKey());
        var staged = site.resolve(SOLUTION).resolveSibling(index++ + "-" + target.getFileName());
        Files.write(staged, entry.getValue());
        sources.add(site.relativize(staged).toString());
        changes.add(
            Map.of(
                "kind",
                "dataFile",
                "oldUri",
                staged.toUri().toString(),
                "newUri",
                target.toUri().toString(),
                "fingerprint",
                hash(entry.getValue())));
      }
      var design = site.resolve("decks.ae");
      var text = Files.readString(design);
      var end = Map.of("line", text.chars().filter(c -> c == '\n').count(), "character", 0L);
      var edit = new java.util.LinkedHashMap<String, Object>();
      edit.put("kind", "designFile");
      edit.put("uri", design.toUri().toString());
      edit.put("version", null);
      edit.put("fingerprint", hash(Files.readAllBytes(design)));
      edit.put(
          "edits", List.of(Map.of("range", Map.of("start", end, "end", end), "newText", block)));
      changes.add(edit);
      java.util.Collections.sort(sources);
      reply.put("files", sources);
      storeResult = reply;
    }

    private static String hash(byte[] bytes) throws Exception {
      return "sha256:"
          + java.util.HexFormat.of()
              .formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    final List<Sent> sent = new CopyOnWriteArrayList<>();

    private Channel(Path site, boolean discardFails) {
      this.site = site.toUri().toString();
      this.discardFails = discardFails;
    }

    @Override
    public CompletableFuture<Object> request(String method, Map<String, Object> params) {
      sent.add(new Sent(method, params));
      if (method.equals("ae/job/discard")) discardSent.complete(null);
      if (storeResult != null && method.equals("ae/job/result") && DONE.equals(params.get("job")))
        return CompletableFuture.completedFuture(storeResult);
      if (discardResponse != null && method.equals("ae/job/discard")) return discardResponse;
      if (discardFails && method.equals("ae/job/discard"))
        return CompletableFuture.failedFuture(new IOException("The connection to ae serve ended."));
      return recorded.request(method, params).thenApply(this::here);
    }

    @Override
    public boolean notify(String method, Map<String, Object> params, Object coalesceKey) {
      return recorded.notify(method, params, coalesceKey);
    }

    @Override
    public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
      return recorded.subscribe(method, listener);
    }

    /// The methods asked of the channel, in order.
    List<String> methods() {
      return sent.stream().map(Sent::method).toList();
    }

    private Object here(Object json) {
      if (json instanceof String text) return text.replace("file:///site/", site);
      if (json instanceof List<?> list) {
        var out = new ArrayList<Object>();
        for (var item : list) out.add(here(item));
        return out;
      }
      if (json instanceof Map<?, ?> map) {
        var out = new LinkedHashMap<String, Object>();
        for (var entry : map.entrySet()) out.put((String) entry.getKey(), here(entry.getValue()));
        return out;
      }
      return json;
    }
  }
}
