package org.assemblyengine.studio;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.assemblyengine.studio.json.Json;

/// A site with the job directories one `ae --json solve --stale` run leaves, and that run's output,
/// modeled on the engine's `solve-stale/chain` conformance case. Every job lays its element's
/// solved file, and every job also stages `ground.bin` in one shared store, captured as the job
/// before it left it, so accepting the set must chain the store through the set's earlier offers
/// and write the last job's bytes.
public final class StaleSetSite {
  public static final String COMPONENT = "test.chain";
  public static final String STORE = "data/stores/" + COMPONENT;
  public static final String GROUND = STORE + "/ground.bin";
  public static final String DESIGN = "trunk { }\nbridge { }\ncut { }\n";

  private final Path site;
  private final List<String> elements;
  private final List<String> jobs = new ArrayList<>();
  private final List<Object> results = new ArrayList<>();

  private StaleSetSite(Path site, List<String> elements) {
    this.site = site;
    this.elements = List.copyOf(elements);
  }

  /// Writes the site, with an accepted solved file for each element and `ground.bin` as it was
  /// before the run, then each job's directory and result in solve order.
  public static StaleSetSite create(Path site, List<String> elements) throws IOException {
    var set = new StaleSetSite(site, elements);
    Files.createDirectories(site);
    Files.writeString(site.resolve("site.ae"), "site chain {\n  language = 1\n}\n");
    Files.writeString(site.resolve("design.ae"), DESIGN);
    put(site, GROUND, "ground before");
    for (var element : elements) put(site, data(element), "accepted " + element);
    var ground = "ground before";
    for (var element : elements) {
      var job = job(element);
      set.jobs.add(job);
      put(site, solution(job), "solved " + element);
      put(site, staged(job), "ground after " + element);
      set.results.add(set.result(element, job, ground));
      ground = "ground after " + element;
    }
    return set;
  }

  public static String data(String element) {
    return "data/solved/" + element + ".solved";
  }

  public static String job(String element) {
    return sha(element).substring(7);
  }

  public static String solution(String job) {
    return ".ae/jobs/" + job + "/solution";
  }

  public static String staged(String job) {
    return ".ae/jobs/" + job + "/store/ground.bin";
  }

  public List<String> jobs() {
    return jobs;
  }

  /// The run's standard output, exit 0.
  public String stdout() {
    var lines = new ArrayList<Object>();
    lines.add(Map.of("event", "started", "command", "solve", "stale", true));
    for (int i = 0; i < elements.size(); i++)
      lines.add(
          Map.of(
              "event",
              "job",
              "job",
              jobs.get(i),
              "element",
              elements.get(i),
              "component",
              COMPONENT,
              "solver",
              "lay"));
    lines.add(Map.of("event", "finished", "review", results));
    var text = new StringBuilder();
    for (var line : lines) text.append(Json.encode(line)).append('\n');
    return text.toString();
  }

  private Object result(String element, String job, String groundBefore) throws IOException {
    var designHash = sha(DESIGN);
    var solvedHash = sha("solved " + element);
    var solved = new LinkedHashMap<String, Object>();
    solved.put("kind", "solvedFile");
    solved.put("oldUri", uri(solution(job)));
    solved.put("newUri", uri(data(element)));
    solved.put("designUri", uri("design.ae"));
    solved.put("version", null);
    solved.put("previousFingerprint", sha("accepted " + element));
    solved.put("designFingerprint", designHash);
    solved.put("solutionFingerprint", solvedHash);
    var captured = new TreeMap<String, String>(Map.of("ground.bin", sha(groundBefore)));
    var rows = captured.entrySet().stream().map(e -> List.of(e.getKey(), e.getValue())).toList();
    var store =
        Map.of(
            "kind",
            "solverStore",
            "directory",
            STORE,
            "files",
            List.of(
                Map.of(
                    "oldUri", uri(staged(job)),
                    "path", "ground.bin",
                    "newUri", uri(GROUND),
                    "fingerprint", sha("ground after " + element))),
            "designFingerprint",
            designHash,
            "solutionFingerprint",
            solvedHash,
            "fingerprint",
            sha(Json.encode(rows)));
    var result = new LinkedHashMap<String, Object>();
    result.put("edit", Map.of("documentChanges", List.of(solved, store)));
    result.put("files", List.of(solution(job), staged(job)));
    result.put("job", job);
    result.put("outcome", "done");
    result.put("refused", null);
    result.put("report", Map.of("stops", List.of(), "summary", "laid " + element));
    return result;
  }

  private String uri(String path) {
    return site.resolve(path).toUri().toString();
  }

  public static void put(Path site, String path, String text) throws IOException {
    var file = site.resolve(path);
    Files.createDirectories(file.getParent());
    Files.writeString(file, text);
  }

  public static String sha(String text) {
    try {
      return "sha256:"
          + HexFormat.of()
              .formatHex(
                  MessageDigest.getInstance("SHA-256")
                      .digest(text.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
