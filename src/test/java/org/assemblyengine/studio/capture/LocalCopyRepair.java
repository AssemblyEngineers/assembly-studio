package org.assemblyengine.studio.capture;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.WorldServeFixture;

/// Repairs the walk's own copy of the railway sample so Apply and Roll back can reach their
/// confirmation.
///
/// The bundled sample is built to show a site that refuses world changes: its recorded Apply
/// receipt names a request fingerprint with no request file beside it and an ownership index that
/// the site does not hold, so Studio reads the receipt store as partly published, and both saved
/// plans record blocking findings. Studio is right to refuse both commands there, so a walk that
/// should reach the confirmation needs a site where the store is complete and one plan is clear.
/// Only the copy under the walk's scratch home is changed. The files under `demo/` stay as they
/// are, because the sample's refusals are what other walks and tests record.
///
/// The files follow the engine contracts as Studio reads them (`ReceiptStoreEntry`,
/// `ReceiptRequestSchema`, `OwnershipIndexInspection`, `PlanDirectoryInspection`). Every file is
/// canonical JSON with sorted keys and no spaces. The request is keyed `<plan>:<receipt>`. The
/// receipt's `request` and `result.request` are the SHA-256 of the request file's bytes,
/// `result.cells` counts the request's cells, and `index.after` is the SHA-256 of the index
/// manifest. A plan ID is derived from its manifest, so the clear plan is a new folder with its own
/// ID rather than an edit of a recorded one.
final class LocalCopyRepair {
  static final String RECEIPT = "r-000000000001";
  // The plan the sample's receipt records. It has no folder in the sample, which the receipt store
  // allows: a receipt outlives the plan it applied.
  private static final String RECEIPT_PLAN = "p-1c07e2d4a8b60e13";
  private static final String KEY = RECEIPT_PLAN + ":" + RECEIPT;
  private static final String SOURCE_PLAN = "p-6078b9ce6df0ac89";
  private static final int CELLS = 4;
  private static final Pattern INFO =
      Pattern.compile(",\"info\":\\{\"engine\":\\{[^}]*\\},[^}]*\\}");
  private static final Pattern PLAN_ID = Pattern.compile(",\"plan_id\":\"p-[0-9a-f]{16}\"");

  private LocalCopyRepair() {}

  record Converted(WorldInspection.World world, String plan) {}

  /// Conversion imports every saved plan as history. Write the current plan only after the
  /// Engine has assigned the world and assembly names and imported the repaired receipt.
  static Converted convert(Path engine, Path site) throws IOException {
    repairStore(site);
    var registry =
        Files.readAllBytes(site.resolve(".ae/plans").resolve(SOURCE_PLAN).resolve("registry.json"));
    WorldServeFixture.convert(engine, site);
    var world = WorldServeFixture.scope(engine, site).inspection();
    return new Converted(world, currentPlan(world, registry));
  }

  static void repairLegacy(Path site) throws IOException {
    repairStore(site);
    clearPlan(site.resolve(".ae/plans"));
  }

  private static void repairStore(Path site) throws IOException {
    site = site.toRealPath();
    if (!site.toString().contains("/build/tmp/"))
      throw new IllegalArgumentException("Only a copy under build/tmp is repaired: " + site);
    var request = request();
    var index = indexManifest();
    var entry = site.resolve("receipts").resolve(RECEIPT);
    Files.write(entry.resolve("request.json"), request);
    Files.writeString(entry.resolve("receipt.json"), receipt(sha256(request), sha256(index)));
    Files.createDirectories(site.resolve("index"));
    Files.write(site.resolve("index/manifest.json"), index);
  }

  /// A single write on the fence, using the sample's block list. Keep the imported plans intact.
  private static String currentPlan(WorldInspection.World world, byte[] registry)
      throws IOException {
    var format = world.format();
    var element = format.assembly() + ".fence_rent_line";
    var cells =
        """
        [{"at":[92,65,-42],"from":{"block":"minecraft:air","properties":{}},"kind":"write","owner":{"element":"%s","role":"core:base"},"to":{"block":"minecraft:spruce_fence","properties":{}}}]
        """
            .formatted(element)
            .strip()
            .getBytes(StandardCharsets.UTF_8);
    var order = "{\"units\":[[[92,65,-42]]]}".getBytes(StandardCharsets.UTF_8);
    var files = new TreeMap<String, String>();
    files.put("cells/c.5.-3.json", sha256(cells));
    files.put("order.json", sha256(order));
    files.put("registry.json", sha256(registry));
    var manifest = new TreeMap<String, Object>();
    manifest.put("assembly", format.assembly());
    manifest.put("blocking", false);
    manifest.put("dimension", world.assembly().dimension());
    manifest.put("elements", List.of(element));
    manifest.put("files", files);
    manifest.put("format", 2);
    // The walk only reviews this fixture. No live model, Engine build or snapshot produced it.
    var fixture = sha256(cells);
    manifest.put("model", fixture);
    manifest.put(
        "roles", Map.of("core:base", new TreeMap<>(Map.of("class", "body", "scoped", false))));
    manifest.put("world", format.world());
    var id = "p-" + sha256(Json.encode(manifest).getBytes(StandardCharsets.UTF_8)).substring(7, 23);
    manifest.put(
        "info", new TreeMap<>(Map.of("engine", Map.of("build", fixture), "snapshot", fixture)));
    manifest.put("plan_id", id);
    var folder = format.root().resolve(".ae-world/plans").resolve(id);
    Files.createDirectories(folder.resolve("cells"));
    Files.write(folder.resolve("cells/c.5.-3.json"), cells);
    Files.write(folder.resolve("order.json"), order);
    Files.write(folder.resolve("registry.json"), registry);
    Files.writeString(folder.resolve("manifest.json"), Json.encode(manifest));
    return id;
  }

  /// One unit of four cells along the platform edge, each turning air into stone bricks.
  private static byte[] request() {
    var cells = new StringBuilder();
    for (int i = 0; i < CELLS; i++) {
      if (i > 0) cells.append(',');
      cells
          .append("{\"at\":[")
          .append(96 + i)
          .append(",64,-40],\"expect\":{\"block\":\"minecraft:air\",\"properties\":{}},")
          .append("\"write\":{\"block\":\"minecraft:stone_bricks\",\"properties\":{}}}");
    }
    var json =
        "{\"dimension\":\"minecraft:overworld\",\"key\":\""
            + KEY
            + "\",\"masks\":{},\"not_after_tick\":2210600,\"units\":[["
            + cells
            + "]]}";
    return json.getBytes(StandardCharsets.UTF_8);
  }

  /// An index that records the receipt and owns no cells yet, the smallest one the contract allows.
  private static byte[] indexManifest() {
    var json =
        "{\"elements\":{},\"files\":{},\"next_element\":1,\"next_role\":1,\"receipt\":\""
            + RECEIPT
            + "\",\"roles\":{}}";
    return json.getBytes(StandardCharsets.UTF_8);
  }

  /// The sample's receipt with its fingerprints and cell counts made to match the files above.
  private static String receipt(String request, String index) {
    return "{\"index\":{\"after\":\""
        + index
        + "\"},\"kind\":\"apply\",\"plan_id\":\""
        + RECEIPT_PLAN
        + "\",\"receipt_id\":\""
        + RECEIPT
        + "\",\"request\":\""
        + request
        + "\",\"result\":{\"cells\":"
        + CELLS
        + ",\"finished_tick\":2210440,\"id\":\"tx-"
        + sha256(KEY.getBytes(StandardCharsets.UTF_8)).substring("sha256:".length())
        + "\",\"key\":\""
        + KEY
        + "\",\"request\":\""
        + request
        + "\",\"state\":\"done\",\"written\":"
        + CELLS
        + "},\"server\":\"sandbox-1\",\"state\":\"done\"}";
  }

  /// Copies the sample plan into a folder named for its manifest with `blocking` false. The ID is
  /// the first 16 hex digits of the SHA-256 of the manifest without `plan_id` and `info`.
  private static String clearPlan(Path plans) throws IOException {
    var source = plans.resolve(SOURCE_PLAN);
    var text = Files.readString(source.resolve("manifest.json"));
    if (!text.startsWith("{\"blocking\":true,"))
      throw new IllegalStateException("The sample plan " + SOURCE_PLAN + " changed shape.");
    var clear = text.replaceFirst("\"blocking\":true", "\"blocking\":false");
    var identity = PLAN_ID.matcher(INFO.matcher(clear).replaceFirst("")).replaceFirst("");
    var id = "p-" + sha256(identity.getBytes(StandardCharsets.UTF_8)).substring(7, 23);
    var target = plans.resolve(id);
    try (var files = Files.walk(source)) {
      for (var file : files.toList()) {
        var copy = target.resolve(source.relativize(file).toString());
        if (Files.isDirectory(file)) Files.createDirectories(copy);
        else if (!file.getFileName().toString().equals("manifest.json")) Files.copy(file, copy);
      }
    }
    // Written last, so the new plan is the newest and the one the Plan pane shows.
    Files.writeString(
        target.resolve("manifest.json"),
        PLAN_ID.matcher(clear).replaceFirst(",\"plan_id\":\"" + id + "\""));
    return id;
  }

  static String sha256(byte[] bytes) {
    try {
      return "sha256:"
          + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException e) {
      throw new AssertionError(e);
    }
  }
}
