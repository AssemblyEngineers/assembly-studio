package org.assemblyengine.studio.artifacts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PlanDirectoryInspectionTest {
  private static final List<String> CASES =
      List.of("one-box", "adopt-all-in-place", "staged", "views", "door-in-air");

  /// The ten header bytes of the retired layout, which is all a refused file needs to be.
  private static final byte[] GZIP_MEMBER = {0x1f, (byte) 0x8b, 8, 0, 0, 0, 0, 0, 0, (byte) 0xff};

  @TempDir Path temporary;

  @Test
  void inspectsAllPinnedPlanDirectoriesAsUnverified() throws Exception {
    for (String name : CASES) {
      Path site = copyFixture(name, name);
      String id = planId(site);

      var result = PlanInspection.inspect(site, id);

      assertEquals(
          PlanInspection.Status.UNVERIFIED, result.status(), name + ": " + result.reason());
      assertNotNull(result.manifest(), name);
      assertEquals(id, result.manifest().planId(), name);
    }
  }

  @Test
  void projectsTheStageLimitOnlyAfterCheckingTheCellsInEachUnit() throws Exception {
    Path site = copyFixture("staged", "multi-cell-unit");
    var order = (Map<?, ?>) ArtifactJson.parse(Files.readString(planFile(site, "order.json")));
    var units = (List<?>) order.get("units");
    var first = ((List<?>) units.get(0)).getFirst();
    var second = ((List<?>) units.get(1)).getFirst();
    List<Object> grouped = new ArrayList<>(units.subList(2, units.size()));
    grouped.addFirst(List.of(first, second));
    replaceCompanion(site, "order.json", CanonicalJson.encode(Map.of("units", grouped)));
    replaceCompanion(site, "stages.json", "{\"max_cells\":300,\"stages\":[255]}");

    var result = PlanInspection.inspect(site, planId(site));
    assertEquals(PlanInspection.Status.UNVERIFIED, result.status(), result.reason());
    assertEquals(256, result.cells().cells().size());
    assertEquals(Optional.of(new PlanInspection.Staging(1, 300)), result.manifest().staging());

    replaceCompanion(site, "stages.json", "{\"max_cells\":255,\"stages\":[255]}");
    assertFailure(site, PlanInspection.Status.MALFORMED, "Stage exceeds max_cells");
  }

  @Test
  void capturesPinnedCellsOnlyAfterCompleteInspection() throws Exception {
    Path write = oneBox("cell-write");
    var result = PlanInspection.inspect(write, planId(write));
    assertEquals(PlanCells.Status.AVAILABLE, result.cells().status());
    assertEquals(256, result.cells().cells().size());
    var first = result.cells().cells().getFirst();
    assertEquals(PlanCells.Kind.WRITE, first.kind());
    assertEquals(new PlanCells.Owner("floor", "core:base"), first.owner());
    assertEquals("minecraft:stone", first.to().block());
    assertEquals("minecraft:chest", first.from().block());
    assertNotNull(first.from().payload());
    assertThrows(UnsupportedOperationException.class, () -> result.cells().cells().clear());
    assertThrows(UnsupportedOperationException.class, () -> first.from().properties().clear());
    Path confirmed = copyFixture("adopt-all-in-place", "cell-confirm");
    var confirm = PlanInspection.inspect(confirmed, planId(confirmed)).cells().cells().getFirst();
    assertEquals(PlanCells.Kind.CONFIRM, confirm.kind());
    assertNull(confirm.to());
    assertEquals("minecraft:stone", confirm.from().block());
    Files.writeString(planFile(write, "registry.json"), "{}");
    var invalid = PlanInspection.inspect(write, planId(write));
    assertEquals(PlanCells.Status.UNAVAILABLE, invalid.cells().status());
    assertTrue(invalid.cells().cells().isEmpty());
    assertEquals(256, result.cells().cells().size());
  }

  @Test
  void preservesExplicitConflictCoownerAndOwnerlessClear() throws Exception {
    Path site = oneBox("cell-kinds");
    replaceCompanion(site, "order.json", "{\"units\":[[[0,0,0]],[[1,0,0]]]}");
    replaceCompanion(
        site,
        "cells/c.0.0.json",
        "["
            + "{\"at\":[0,0,0],\"co_owners\":[\"other\"],\"from\":{\"block\":\"minecraft:air\",\"properties\":{}},\"kind\":\"write\",\"owner\":{\"element\":\"floor\",\"role\":\"core:base\"},\"to\":{\"block\":\"minecraft:stone\",\"properties\":{}}},"
            + "{\"at\":[1,0,0],\"from\":{\"block\":\"minecraft:stone\",\"properties\":{}},\"kind\":\"clear\",\"owner\":null},"
            + "{\"at\":[2,0,0],\"elements\":[\"floor\",\"other\"],\"kind\":\"conflict\"}]");
    updateManifest(site, java.util.Map.of("elements", java.util.List.of("floor", "other")));
    var result = PlanInspection.inspect(site, planId(site));
    assertEquals(PlanInspection.Status.UNVERIFIED, result.status(), result.reason());
    var cells = result.cells().cells();
    assertEquals(List.of("other"), cells.get(0).coOwners());
    assertEquals(PlanCells.Kind.CLEAR, cells.get(1).kind());
    assertNull(cells.get(1).owner());
    assertNull(cells.get(1).to());
    assertEquals(PlanCells.Kind.CONFLICT, cells.get(2).kind());
    assertEquals(List.of("floor", "other"), cells.get(2).contenders());
    assertNull(cells.get(2).owner());
    assertNull(cells.get(2).from());
  }

  @Test
  void validEmptyAndUnrepresentableCellsNeverYieldPartialSnapshot() throws Exception {
    Path empty = oneBox("cell-empty");
    replaceCompanion(empty, "order.json", "{\"units\":[]}");
    Path cellFile = planFile(empty, "cells/c.0.0.json");
    Files.delete(cellFile);
    updateManifest(
        empty, java.util.Map.of("files", withoutCellFile(empty), "roles", java.util.Map.of()));
    var emptyResult = PlanInspection.inspect(empty, planId(empty));
    assertEquals(PlanInspection.Status.UNVERIFIED, emptyResult.status(), emptyResult.reason());
    assertEquals(PlanCells.Status.AVAILABLE, emptyResult.cells().status());
    assertTrue(emptyResult.cells().cells().isEmpty());
    assertTrue(emptyResult.manifest().staging().isEmpty());

    replaceCompanion(empty, "stages.json", "{\"max_cells\":5,\"stages\":[]}");
    var zeroStages = PlanInspection.inspect(empty, planId(empty));
    assertEquals(PlanInspection.Status.UNVERIFIED, zeroStages.status(), zeroStages.reason());
    assertEquals(Optional.of(new PlanInspection.Staging(0, 5)), zeroStages.manifest().staging());

    Path overflow = oneBox("cell-coordinate");
    replaceCompanion(overflow, "order.json", "{\"units\":[]}");
    replaceCompanion(
        overflow,
        "cells/c.0.0.json",
        "[{\"at\":[0,2147483648,0],\"elements\":[\"floor\",\"other\"],\"kind\":\"conflict\"}]");
    updateManifest(
        overflow,
        java.util.Map.of("elements", List.of("floor", "other"), "roles", java.util.Map.of()));
    var unavailable = PlanInspection.inspect(overflow, planId(overflow));
    assertEquals(PlanInspection.Status.UNVERIFIED, unavailable.status(), unavailable.reason());
    assertEquals(PlanCells.Status.UNSUPPORTED_COORDINATE, unavailable.cells().status());
    assertEquals(
        "Some cells in this plan are outside the range Studio can show.",
        unavailable.cells().reason());
    assertTrue(unavailable.cells().cells().isEmpty());
  }

  @Test
  void oversizedSnapshotIsRefusedWithoutPartialCells() throws Exception {
    Path site = oneBox("cell-limit");
    replaceCompanion(site, "order.json", "{\"units\":[]}");
    var json = new StringBuilder("[");
    for (int i = 0; i <= PlanDirectoryInspection.MAX_CELLS; i++) {
      if (i != 0) json.append(',');
      json.append("{\"at\":[")
          .append(i % 16)
          .append(',')
          .append(i / 256)
          .append(',')
          .append((i / 16) % 16)
          .append("],\"elements\":[\"floor\",\"other\"],\"kind\":\"conflict\"}");
    }
    json.append(']');
    replaceCompanion(site, "cells/c.0.0.json", json.toString());
    updateManifest(
        site, java.util.Map.of("elements", List.of("floor", "other"), "roles", java.util.Map.of()));
    var result = PlanInspection.inspect(site, planId(site));
    assertEquals(PlanInspection.Status.UNVERIFIED, result.status(), result.reason());
    assertEquals(PlanCells.Status.LIMIT_EXCEEDED, result.cells().status());
    assertEquals("This plan has more cells than Studio can count here.", result.cells().reason());
    assertTrue(result.cells().cells().isEmpty());
  }

  @Test
  void exposesBuiltinAndCustomViewsFromTheValidatedBytes() throws Exception {
    Path builtin = oneBox("builtin-views");
    assertEquals(
        List.of("iso", "top"), PlanInspection.inspect(builtin, planId(builtin)).manifest().views());

    Path custom = copyFixture("views", "custom-view-names");
    var observed = PlanInspection.inspect(custom, planId(custom));
    assertEquals(PlanInspection.Status.UNVERIFIED, observed.status());
    assertEquals(List.of("aerial", "hall", "iso", "top"), observed.manifest().views());
    assertThrows(UnsupportedOperationException.class, () -> observed.manifest().views().clear());

    Path views = planFile(custom, "views.json");
    Files.writeString(views, Files.readString(views).replace("aerial", "other"));
    var changed = PlanInspection.inspect(custom, planId(custom));
    assertEquals(PlanInspection.Status.MALFORMED, changed.status());
    assertNull(changed.manifest());
    assertEquals(List.of("aerial", "hall", "iso", "top"), observed.manifest().views());
  }

  @Test
  void distinguishesAbsentDeclaredFileFromUnlistedRootAndCellFiles() throws Exception {
    Path missing = oneBox("missing");
    Files.delete(planFile(missing, "registry.json"));
    assertFailure(missing, PlanInspection.Status.PARTIAL, "Declared plan file is absent");

    Path extraRoot = oneBox("extra-root");
    Files.createFile(planDir(extraRoot).resolve("surprise.json"));
    assertFailure(extraRoot, PlanInspection.Status.MALFORMED, "Unlisted plan file: surprise.json");

    Path extraCell = oneBox("extra-cell");
    Files.createFile(planDir(extraCell).resolve("cells/extra.json"));
    assertFailure(
        extraCell, PlanInspection.Status.MALFORMED, "Unlisted plan file: cells/extra.json");
  }

  /// Claude Code makes an empty `.claude/.cc-writes` folder where an agent's shell is. The engine's
  /// reader reads only files, so such a plan is still the plan it was, and Studio says so too. A
  /// file or a link in such a folder is refused as the engine refuses it.
  @Test
  void aFolderWithNoFileInItLeavesThePlanAsItWas() throws Exception {
    Path agent = oneBox("agent-folder");
    Files.createDirectories(planDir(agent).resolve(".claude/.cc-writes"));
    Files.createDirectories(planDir(agent).resolve("cells/empty"));
    var result = PlanInspection.inspect(agent, planId(agent));
    assertEquals(PlanInspection.Status.UNVERIFIED, result.status(), result.reason());
    assertNotNull(result.manifest());

    Path staged = oneBox("agent-file");
    Files.createDirectories(planDir(staged).resolve(".claude/.cc-writes"));
    Files.createFile(planDir(staged).resolve(".claude/.cc-writes/order.json.tmp.1"));
    assertFailure(
        staged,
        PlanInspection.Status.MALFORMED,
        "Unlisted plan file: .claude/.cc-writes/order.json.tmp.1");

    Path nestedCell = oneBox("nested-cell");
    Files.createDirectories(planDir(nestedCell).resolve("cells/more"));
    Files.createFile(planDir(nestedCell).resolve("cells/more/c.1.1.json"));
    assertFailure(
        nestedCell, PlanInspection.Status.MALFORMED, "Unlisted plan file: cells/more/c.1.1.json");

    Path linked = oneBox("agent-link");
    Files.createDirectories(planDir(linked).resolve(".claude"));
    Files.createSymbolicLink(
        planDir(linked).resolve(".claude/.cc-writes"), planDir(linked).resolve("cells"));
    assertFailure(linked, PlanInspection.Status.REFUSED, "Symbolic link in plan directory");
  }

  @Test
  void refusesSymlinksAndReportsNonRegularPlanFiles() throws Exception {
    Path linked = oneBox("symlink");
    Path link = planDir(linked).resolve("linked.json");
    Files.createSymbolicLink(link, planFile(linked, "registry.json"));
    assertFailure(linked, PlanInspection.Status.REFUSED, "Symbolic link in plan directory");

    Path nonRegular = oneBox("nonregular");
    Path registry = planFile(nonRegular, "registry.json");
    Files.delete(registry);
    Files.createDirectory(registry);
    assertFailure(
        nonRegular,
        PlanInspection.Status.UNREADABLE,
        "Plan entry is not a regular file: registry.json");
  }

  @Test
  void rejectsNoncanonicalCompanionJson() throws Exception {
    Path noncanonical = oneBox("noncanonical-json");
    Path registry = planFile(noncanonical, "registry.json");
    Files.writeString(registry, " " + Files.readString(registry));
    assertFailure(noncanonical, PlanInspection.Status.MALFORMED, "canonical");
  }

  @Test
  void refusesAPlanDirectoryHoldingAGzFile() throws Exception {
    Path rootFile = oneBox("gz-root");
    Files.write(planDir(rootFile).resolve("order.json.gz"), GZIP_MEMBER);
    assertFailure(rootFile, PlanInspection.Status.MALFORMED, "retired plan layout");

    Path cellFile = oneBox("gz-cell");
    Files.write(planDir(cellFile).resolve("cells/c.0.0.json.gz"), GZIP_MEMBER);
    assertFailure(cellFile, PlanInspection.Status.MALFORMED, "cells/c.0.0.json.gz");

    // A plan made as the gzip layout wrote it has no plain files at all.
    Path retired = oneBox("gz-layout");
    Path directory = planDir(retired);
    Files.move(directory.resolve("order.json"), directory.resolve("order.json.gz"));
    Files.move(directory.resolve("cells/c.0.0.json"), directory.resolve("cells/c.0.0.json.gz"));
    var files = new LinkedHashMap<String, Object>(manifestFiles(retired));
    files.put("order.json.gz", files.remove("order.json"));
    files.put("cells/c.0.0.json.gz", files.remove("cells/c.0.0.json"));
    updateManifest(retired, Map.of("files", files));
    var result = PlanInspection.inspect(retired, planId(retired));
    assertEquals(PlanInspection.Status.MALFORMED, result.status(), result.reason());
    assertTrue(result.reason().contains("retired plan layout"), result.reason());
    assertNull(result.manifest());
  }

  @Test
  void acceptsAPlanMadeByTheEngine() throws Exception {
    Path source =
        Path.of(getClass().getResource("/org/assemblyengine/studio/artifacts/engine-plan").toURI());
    Path site = copyTree(source, "engine-plan");
    var result = PlanInspection.inspect(site, "p-d974fc443ec0eede");
    assertEquals(PlanInspection.Status.UNVERIFIED, result.status(), result.reason());
    assertTrue(result.manifest().blocking());
    assertEquals(4, result.manifest().elementCount());
    assertEquals(PlanCells.Status.AVAILABLE, result.cells().status());
    assertFalse(result.cells().cells().isEmpty());
    assertEquals(
        PlanCellFiles.Status.AVAILABLE,
        PlanCellFiles.read(site.resolve(".ae/plans/p-d974fc443ec0eede")).status());
  }

  @Test
  void rejectsCompanionContentFingerprintAndManifestIdentityChanges() throws Exception {
    Path changedContent = oneBox("changed-content");
    Path registry = planFile(changedContent, "registry.json");
    String content = Files.readString(registry);
    assertTrue(content.contains("minecraft:stone"));
    Files.writeString(registry, content.replaceFirst("minecraft:stone", "minecraft:stona"));
    assertFailure(
        changedContent, PlanInspection.Status.MALFORMED, "fingerprint mismatch: registry.json");

    Path changedIdentity = oneBox("changed-identity");
    Path manifest = planDir(changedIdentity).resolve("manifest.json");
    String manifestText = Files.readString(manifest);
    assertTrue(manifestText.contains("\"blocking\":false"));
    Files.writeString(manifest, manifestText.replace("\"blocking\":false", "\"blocking\":true"));
    assertFailure(
        changedIdentity,
        PlanInspection.Status.MALFORMED,
        "Plan ID does not match manifest identity");
  }

  @Test
  void distinguishesCompanionResourceRefusalsFromInvalidUtf8() throws Exception {
    Path oversized = oneBox("oversized-companion");
    Files.write(planFile(oversized, "registry.json"), new byte[1_048_577]);
    assertFailure(
        oversized, PlanInspection.Status.REFUSED, "Plan file is larger than 1 MB: registry.json");

    Path nested = oneBox("nested-companion");
    Files.writeString(planFile(nested, "registry.json"), "[".repeat(33) + "0" + "]".repeat(33));
    assertFailure(nested, PlanInspection.Status.REFUSED, "nesting limit");

    Path invalidUtf8 = oneBox("invalid-utf8-companion");
    Files.write(planFile(invalidUtf8, "registry.json"), new byte[] {(byte) 0xff});
    assertFailure(invalidUtf8, PlanInspection.Status.MALFORMED, "Plan JSON is not UTF-8");
  }

  @Test
  void validatesCompanionSchemasAndRelationshipsAfterMatchingHashes() throws Exception {
    Path unknown = oneBox("unknown-registry-member");
    replaceCompanion(
        unknown,
        "registry.json",
        "{\"blocks\":{},\"extra\":true,\"game\":\"test\",\"mods\":{\"test\":\"1\"}}");
    assertFailure(unknown, PlanInspection.Status.UNSUPPORTED, "Unknown block list field");

    Path malformed = oneBox("invalid-order-shape");
    replaceCompanion(malformed, "order.json", "{\"units\":[[]]}");
    assertFailure(malformed, PlanInspection.Status.MALFORMED, "Invalid plan companion");

    Path omitted = oneBox("omitted-written-cells");
    replaceCompanion(omitted, "order.json", "{\"units\":[]}");
    assertFailure(omitted, PlanInspection.Status.MALFORMED, "Order omits a written cell");

    Path stages = copyFixture("staged", "stage-overflow");
    replaceCompanion(stages, "stages.json", "{\"max_cells\":100,\"stages\":[9223372036854775807]}");
    assertFailure(stages, PlanInspection.Status.MALFORMED, "Stages exceed");

    Path nullLook = copyFixture("views", "null-view-look");
    replaceCompanion(
        nullLook,
        "views.json",
        "{\"views\":[{\"box\":{\"max\":[1,1,1],\"min\":[0,0,0]},\"look\":null,\"name\":\"example\"}]}");
    assertFailure(nullLook, PlanInspection.Status.MALFORMED, "Invalid plan companion");
  }

  @Test
  void opensAPlanThatLeavesBlocksFloating() throws Exception {
    Path site = copyFixture("door-in-air", "floating");
    var result = PlanInspection.inspect(site, planId(site));
    assertEquals(PlanInspection.Status.UNVERIFIED, result.status(), result.reason());
    assertFalse(result.manifest().blocking());
    assertEquals(2, result.cells().cells().size());
    var reviewed = MutationArtifactInspection.plan(site, planId(site));
    assertTrue(reviewed.available(), reviewed.refusal());
    assertFalse(reviewed.metadata().blocking(), "AE4091 alone leaves the plan open to Apply");

    // A component can hold blocks that stay as they are, which the plan writes no cell for.
    replaceCompanion(
        site, "floating.json", "{\"components\":[[[5,1,1],[6,1,1],[4,1,2]],[[0,2,0],[5,2,1]]]}");
    var unwritten = PlanInspection.inspect(site, planId(site));
    assertEquals(PlanInspection.Status.UNVERIFIED, unwritten.status(), unwritten.reason());
  }

  @Test
  void holdsTheFloatingFileToTheContract() throws Exception {
    Path site = copyFixture("door-in-air", "bad-floating");
    for (String shape :
        List.of(
            "[]",
            "{}",
            "{\"components\":{}}",
            "{\"components\":[]}",
            "{\"components\":[[]]}",
            "{\"components\":[[5,1,1]]}",
            "{\"components\":[[[5,1]]]}",
            "{\"components\":[[[5,1,1,1]]]}",
            "{\"components\":[[[5,\"1\",1]]]}")) {
      replaceCompanion(site, "floating.json", shape);
      assertFailure(site, PlanInspection.Status.MALFORMED, "Invalid plan companion");
    }
    replaceCompanion(site, "floating.json", "{\"components\":[[[5,1,1]]],\"extra\":true}");
    assertFailure(site, PlanInspection.Status.UNSUPPORTED, "Unknown plan companion property");

    // Height orders first, then z, then x.
    for (String cells :
        List.of("[5,2,1],[5,1,1]", "[5,1,2],[5,1,1]", "[6,1,1],[5,1,1]", "[5,1,1],[5,1,1]")) {
      replaceCompanion(site, "floating.json", "{\"components\":[[" + cells + "]]}");
      assertFailure(
          site, PlanInspection.Status.MALFORMED, "Floating cells are not strictly ordered");
    }
    // Each component is held to the one before it, not only to the first.
    for (String components : List.of("[[5,2,1]],[[5,1,1]]", "[[5,1,1]],[[5,3,1]],[[5,2,1]]")) {
      replaceCompanion(site, "floating.json", "{\"components\":[" + components + "]}");
      assertFailure(site, PlanInspection.Status.MALFORMED, "Floating components are out of order");
    }
    replaceCompanion(site, "floating.json", "{\"components\":[[[5,1,1],[5,2,1]],[[5,2,1]]]}");
    assertFailure(site, PlanInspection.Status.MALFORMED, "A cell floats in two components");
  }

  /// The floating file holds every floating cell of a plan, so it may be larger than the others.
  @Test
  void readsAFloatingFileOfSixteenMegabytesAndNoLarger() throws Exception {
    Path site = copyFixture("door-in-air", "large-floating");
    int limit = 16 * 1_048_576;
    replaceCompanion(site, "floating.json", floatingOfSize(limit));
    var largest = PlanInspection.inspect(site, planId(site));
    assertEquals(PlanInspection.Status.UNVERIFIED, largest.status(), largest.reason());

    replaceCompanion(site, "floating.json", floatingOfSize(limit + 1));
    assertFailure(
        site, PlanInspection.Status.REFUSED, "Plan file is larger than 16 MB: floating.json");
  }

  /// One floating component whose canonical file is exactly `size` bytes. Its last cell is as long
  /// as it takes to reach the size, and every earlier one has a lower x.
  private static String floatingOfSize(int size) {
    var json = new StringBuilder("{\"components\":[[");
    String end = ",0,0]]]}";
    int digits = size - json.length() - 1 - end.length();
    for (int x = -2_000_000; digits > 18; x++) {
      json.append('[').append(x).append(",0,0],");
      digits = size - json.length() - 1 - end.length();
    }
    json.append('[').append('1').append("0".repeat(digits - 1)).append(end);
    assertEquals(size, json.length());
    return json.toString();
  }

  private Map<String, Object> withoutCellFile(Path site) throws Exception {
    var files = new LinkedHashMap<>(manifestFiles(site));
    files.remove("cells/c.0.0.json");
    return files;
  }

  @SuppressWarnings("unchecked")
  private Map<String, Object> manifestFiles(Path site) throws Exception {
    var manifest =
        (Map<String, Object>)
            ArtifactJson.parse(Files.readString(planDir(site).resolve("manifest.json")));
    return (Map<String, Object>) manifest.get("files");
  }

  @SuppressWarnings("unchecked")
  private void updateManifest(Path site, Map<String, Object> changes) throws Exception {
    Path directory = planDir(site);
    var manifest =
        new LinkedHashMap<>(
            (Map<String, Object>)
                ArtifactJson.parse(Files.readString(directory.resolve("manifest.json"))));
    manifest.putAll(changes);
    var identity = new LinkedHashMap<>(manifest);
    identity.remove("plan_id");
    identity.remove("info");
    String id =
        "p-"
            + digest(CanonicalJson.encode(identity).getBytes(StandardCharsets.UTF_8))
                .substring(0, 16);
    manifest.put("plan_id", id);
    Files.writeString(directory.resolve("manifest.json"), CanonicalJson.encode(manifest));
    Files.move(directory, directory.resolveSibling(id));
  }

  @SuppressWarnings("unchecked")
  private void replaceCompanion(Path site, String relative, String json) throws Exception {
    Path directory = planDir(site);
    var manifest =
        new LinkedHashMap<String, Object>(
            (Map<String, Object>)
                ArtifactJson.parse(Files.readString(directory.resolve("manifest.json"))));
    byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
    Files.write(directory.resolve(relative), bytes);
    var files = new LinkedHashMap<String, Object>((Map<String, Object>) manifest.get("files"));
    files.put(relative, "sha256:" + digest(bytes));
    manifest.put("files", files);
    var identity = new LinkedHashMap<>(manifest);
    identity.remove("plan_id");
    identity.remove("info");
    String id =
        "p-"
            + digest(CanonicalJson.encode(identity).getBytes(StandardCharsets.UTF_8))
                .substring(0, 16);
    manifest.put("plan_id", id);
    Files.writeString(directory.resolve("manifest.json"), CanonicalJson.encode(manifest));
    Files.move(directory, directory.resolveSibling(id));
  }

  private static String digest(byte[] bytes) throws Exception {
    return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
  }

  private Path oneBox(String destination) throws Exception {
    return copyFixture("one-box", destination);
  }

  private Path copyFixture(String name, String destination) throws Exception {
    return copyTree(fixtureRoot().resolve(name), destination);
  }

  private Path copyTree(Path source, String destination) throws Exception {
    Path site = Files.createTempDirectory(temporary, "plan site " + destination + " ");
    try (var paths = Files.walk(source)) {
      for (Path path : paths.toList()) {
        Path target = site.resolve(source.relativize(path).toString());
        if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) Files.createDirectories(target);
        else Files.copy(path, target, StandardCopyOption.COPY_ATTRIBUTES);
      }
    }
    return site;
  }

  private Path fixtureRoot() throws URISyntaxException {
    return Path.of(getClass().getResource("/contracts/plan-directory").toURI());
  }

  private String planId(Path site) throws Exception {
    try (var plans = Files.newDirectoryStream(site.resolve(".ae/plans"))) {
      return plans.iterator().next().getFileName().toString();
    }
  }

  private Path planDir(Path site) throws Exception {
    return site.resolve(".ae/plans").resolve(planId(site));
  }

  private Path planFile(Path site, String name) throws Exception {
    return planDir(site).resolve(name);
  }

  private void assertFailure(Path site, PlanInspection.Status status, String reason)
      throws Exception {
    var result = PlanInspection.inspect(site, planId(site));
    assertEquals(status, result.status(), result.reason());
    assertTrue(result.reason().contains(reason), result.reason());
    assertNull(result.manifest());
  }
}
