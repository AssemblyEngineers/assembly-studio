package org.assemblyengine.studio.artifacts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RenderInspectionTest {
  private static final String PLAN = "p-5160af9d302b9546";
  private static final String EMPTY_PLAN = "p-5a5850a1858414f8";
  @TempDir Path site;

  @Test
  void acceptsRealEngineSha256EntriesWithoutRelaxingTheIndexShape() throws Exception {
    Path index = RealRenderFixture.install(site).resolve("renders.json");
    String original = Files.readString(index);
    var result = RenderInspection.inspect(site, RealRenderFixture.PLAN);
    assertEquals(RenderInspection.Status.UNVERIFIED, result.status(), result.reason());
    assertEquals(2, result.entries().size());
    var iso = (RenderInspection.Rendered) result.entries().getFirst();
    assertEquals("iso.change.png", iso.filename());
    assertEquals(
        "sha256:280cc2aa1049b57462df7a8ad1fd83ac7820be58823a16759988fd6da59c0889",
        iso.provenance().imageHash());
    assertEquals(new RenderInspection.Position(780, 68, 780), iso.frame().min());
    assertEquals(new RenderInspection.Position(820, 78, 820), iso.frame().max());
    for (String malformed :
        new String[] {
          original.replaceAll(",\"sha256\":\"[^\"]+\"", ""),
          original.replace("\"sha256\":\"sha256:", "\"sha256\":\""),
          original.replace(",\"fallbacks\":", ",\"dhash\":\"0000000000000000\",\"fallbacks\":")
        }) {
      Files.writeString(index, malformed);
      var invalid = RenderInspection.inspect(site, RealRenderFixture.PLAN);
      assertEquals(RenderInspection.Status.MALFORMED, invalid.status(), invalid.reason());
    }
    Files.writeString(index, original.replace("\"image\":", "\"future\":0,\"image\":"));
    assertEquals(
        RenderInspection.Status.UNSUPPORTED,
        RenderInspection.inspect(site, RealRenderFixture.PLAN).status());
  }

  private Path fixture(String plan, String name) throws Exception {
    Path dir = Files.createDirectories(site.resolve(".ae/plans").resolve(plan).resolve("renders"));
    try (var input = getClass().getResourceAsStream("/contracts/render/" + name + ".json")) {
      Files.copy(input, dir.resolve("renders.json"));
    }
    return dir;
  }

  @Test
  void inspectsPinnedRenderedEntriesWithoutVerifyingImages() throws Exception {
    Path dir = fixture(PLAN, "one-box");
    assertEquals(RenderInspection.Status.PARTIAL, RenderInspection.inspect(site, PLAN).status());
    for (String view : new String[] {"iso", "top"})
      for (String image : new String[] {"after", "before", "change"})
        Files.createFile(dir.resolve(view + "." + image + ".png"));
    var result = RenderInspection.inspect(site, PLAN);
    assertEquals(RenderInspection.Status.UNVERIFIED, result.status());
    assertEquals(6, result.entries().size());
    assertEquals("iso.after.png", result.entries().getFirst().filename());
    assertTrue(result.entries().getFirst() instanceof RenderInspection.Rendered);
  }

  private static final String CAMERA =
      "\"camera\":{\"distance\":60,\"orbit\":90,\"shift\":[1,0,-2],\"tilt\":15}";

  @Test
  void readsMovedCameraEntryIntoItsOwnSlot() throws Exception {
    Path dir = fixture(PLAN, "camera-view");
    assertEquals(RenderInspection.Status.PARTIAL, RenderInspection.inspect(site, PLAN).status());
    Files.createFile(dir.resolve("iso.after.png"));
    Files.createFile(dir.resolve("iso.after.camera.png"));
    var result = RenderInspection.inspect(site, PLAN);
    assertEquals(RenderInspection.Status.UNVERIFIED, result.status(), result.reason());
    assertEquals(2, result.entries().size());
    assertEquals(null, result.entries().get(0).camera());
    assertEquals("iso.after.png", result.entries().get(0).filename());
    var moved = (RenderInspection.Rendered) result.entries().get(1);
    assertEquals(
        new RenderInspection.Camera(90, 15, 60, new RenderInspection.Position(1, 0, -2)),
        moved.camera());
    assertEquals("iso.after.camera.png", moved.filename());
  }

  @Test
  void readsMovedCameraOnFailedEntry() throws Exception {
    Path index = fixture(EMPTY_PLAN, "no-cells").resolve("renders.json");
    String topFailure =
        "{\"failed\":{\"cause\":\"no_cells\",\"code\":\"AE7001\",\"message\":\"The view top";
    Files.writeString(
        index,
        Files.readString(index).replace(topFailure, "{" + CAMERA + "," + topFailure.substring(1)));
    var result = RenderInspection.inspect(site, EMPTY_PLAN);
    assertEquals(RenderInspection.Status.UNVERIFIED, result.status(), result.reason());
    var failed = (RenderInspection.Failed) result.entries().get(1);
    assertEquals(90, failed.camera().orbit());
    assertEquals("top.change.camera.png", failed.filename());
  }

  @Test
  void refusesMalformedCameraEntries() throws Exception {
    Path dir = fixture(PLAN, "camera-view");
    Files.createFile(dir.resolve("iso.after.png"));
    Files.createFile(dir.resolve("iso.after.camera.png"));
    Path index = dir.resolve("renders.json");
    String original = Files.readString(index);
    String[][] malformed = {
      {
        "default camera",
        "\"distance\":60,\"orbit\":90,\"shift\":[1,0,-2],\"tilt\":15",
        "\"distance\":100,\"orbit\":0,\"shift\":[0,0,0],\"tilt\":0"
      },
      {"orbit range", "\"orbit\":90", "\"orbit\":360"},
      {"negative orbit", "\"orbit\":90", "\"orbit\":-1"},
      {"tilt range", "\"tilt\":15", "\"tilt\":91"},
      {"distance range", "\"distance\":60", "\"distance\":0"},
      {"distance high", "\"distance\":60", "\"distance\":401"},
      {"shift range", "[1,0,-2]", "[30000001,0,-2]"},
      {"shift arity", "[1,0,-2]", "[1,0]"},
      {"fractional orbit", "\"orbit\":90", "\"orbit\":90.5"},
      {"string orbit", "\"orbit\":90", "\"orbit\":\"90\""},
      {"missing tilt", ",\"tilt\":15", ""},
      {"camera not object", CAMERA, "\"camera\":5"},
      {"null camera", CAMERA, "\"camera\":null"}
    };
    for (String[] change : malformed) {
      Files.writeString(index, original.replace(change[1], change[2]));
      var result = RenderInspection.inspect(site, PLAN);
      assertEquals(RenderInspection.Status.MALFORMED, result.status(), change[0]);
    }
    Files.writeString(index, original.replace("\"orbit\":90", "\"future\":1,\"orbit\":90"));
    assertEquals(
        RenderInspection.Status.UNSUPPORTED,
        RenderInspection.inspect(site, PLAN).status(),
        "unknown camera member");
  }

  @Test
  void ordersDefaultBeforeCameraAndRejectsDuplicates() throws Exception {
    Path dir = fixture(PLAN, "camera-view");
    Files.createFile(dir.resolve("iso.after.png"));
    Files.createFile(dir.resolve("iso.after.camera.png"));
    Path index = dir.resolve("renders.json");
    String original = Files.readString(index);
    int split = original.indexOf("},{\"assets\"") + 1;
    String head = "{\"images\":[";
    String tail = "],\"plan_id\":\"" + PLAN + "\"}";
    String defaultEntry = original.substring(head.length(), split);
    String cameraEntry = original.substring(split + 1, original.indexOf(tail));
    Files.writeString(index, head + cameraEntry + "," + defaultEntry + tail);
    assertEquals(RenderInspection.Status.MALFORMED, RenderInspection.inspect(site, PLAN).status());
    Files.writeString(index, head + cameraEntry + "," + cameraEntry + tail);
    assertEquals(RenderInspection.Status.MALFORMED, RenderInspection.inspect(site, PLAN).status());
    Files.writeString(index, head + defaultEntry + "," + defaultEntry + tail);
    assertEquals(RenderInspection.Status.MALFORMED, RenderInspection.inspect(site, PLAN).status());
  }

  @Test
  void inspectsPinnedFailedEntriesWithoutImage() throws Exception {
    fixture(EMPTY_PLAN, "no-cells");
    var result = RenderInspection.inspect(site, EMPTY_PLAN);
    assertEquals(RenderInspection.Status.UNVERIFIED, result.status());
    assertEquals(
        "AE7001", ((RenderInspection.Failed) result.entries().getFirst()).finding().code());
  }

  @Test
  void rejectsImagesForFailedEntriesAndUnexpectedFiles() throws Exception {
    Path dir = fixture(EMPTY_PLAN, "no-cells");
    Path unexpected = Files.createFile(dir.resolve("iso.before.png"));
    assertEquals(
        RenderInspection.Status.MALFORMED, RenderInspection.inspect(site, EMPTY_PLAN).status());
    Files.delete(unexpected);
    Files.createFile(dir.resolve("extra.txt"));
    assertEquals(
        RenderInspection.Status.MALFORMED, RenderInspection.inspect(site, EMPTY_PLAN).status());
  }

  @Test
  void checksPresentIndexDirectoryEntryTypes() throws Exception {
    Path dir = fixture(EMPTY_PLAN, "no-cells");
    Path lock = Files.createDirectory(dir.resolve(".lock"));
    assertEquals(
        RenderInspection.Status.UNREADABLE, RenderInspection.inspect(site, EMPTY_PLAN).status());
    Files.delete(lock);
    Files.createSymbolicLink(dir.resolve("extra"), dir.resolve("renders.json"));
    assertEquals(
        RenderInspection.Status.REFUSED, RenderInspection.inspect(site, EMPTY_PLAN).status());
  }

  @Test
  void distinguishesUnsupportedAndMalformedSharedFindings() throws Exception {
    Path index = fixture(EMPTY_PLAN, "no-cells").resolve("renders.json");
    String original = Files.readString(index);
    Files.writeString(
        index,
        original.replace(
            "\"code\":\"AE7001\",\"message\":",
            "\"code\":\"AE7001\",\"future\":true,\"message\":"));
    assertEquals(
        RenderInspection.Status.UNSUPPORTED, RenderInspection.inspect(site, EMPTY_PLAN).status());
    Files.writeString(index, original.replace("AE7001", "invalid"));
    assertEquals(
        RenderInspection.Status.MALFORMED, RenderInspection.inspect(site, EMPTY_PLAN).status());
  }

  @Test
  void requiresCanonicalJsonBytes() throws Exception {
    Path index = fixture(EMPTY_PLAN, "no-cells").resolve("renders.json");
    String original = Files.readString(index).stripTrailing();
    String reordered =
        original
            .replace("{\"images\":", "{\"plan_id\":\"" + EMPTY_PLAN + "\",\"images\":")
            .replace(",\"plan_id\":\"" + EMPTY_PLAN + "\"}", "}");
    String[][] mutations = {
      {"leading whitespace", " " + original},
      {"final newline", original + "\n"},
      {"key order", reordered},
      {"alternate escape", original.replace("\"image\"", "\"\\u0069mage\"")}
    };
    for (String[] mutation : mutations) {
      Files.writeString(index, mutation[1]);
      var result = RenderInspection.inspect(site, EMPTY_PLAN);
      assertEquals(RenderInspection.Status.MALFORMED, result.status(), mutation[0]);
      assertTrue(result.reason().toLowerCase().contains("canonical"), mutation[0]);
    }
  }

  @Test
  void rejectsNonObjectOrMissingFailedFinding() throws Exception {
    Path dir =
        Files.createDirectories(site.resolve(".ae/plans").resolve(EMPTY_PLAN).resolve("renders"));
    Path index = dir.resolve("renders.json");
    for (String finding : new String[] {"\"text\"", "[]", "true", "null"}) {
      Files.writeString(
          index,
          "{\"images\":[{\"failed\":"
              + finding
              + ",\"image\":\"before\",\"view\":\"iso\"}],\"plan_id\":\""
              + EMPTY_PLAN
              + "\"}");
      assertEquals(
          RenderInspection.Status.MALFORMED, RenderInspection.inspect(site, EMPTY_PLAN).status());
    }
    Files.writeString(
        index,
        "{\"images\":[{\"image\":\"before\",\"view\":\"iso\"}],\"plan_id\":\""
            + EMPTY_PLAN
            + "\"}");
    assertEquals(
        RenderInspection.Status.MALFORMED, RenderInspection.inspect(site, EMPTY_PLAN).status());
  }

  @Test
  void distinguishesAbsentPendingAndMalformed() throws Exception {
    assertEquals(RenderInspection.Status.ABSENT, RenderInspection.inspect(site, PLAN).status());
    Path dir = fixture(EMPTY_PLAN, "no-cells");
    Path index = dir.resolve("renders.json");
    String original = Files.readString(index);
    Files.createFile(dir.resolve(".pending"));
    assertEquals(
        RenderInspection.Status.PENDING, RenderInspection.inspect(site, EMPTY_PLAN).status());
    Files.delete(dir.resolve(".pending"));
    assertEquals(
        RenderInspection.Status.UNVERIFIED, RenderInspection.inspect(site, EMPTY_PLAN).status());
    Path marker = Files.createSymbolicLink(dir.resolve(".pending"), index);
    assertEquals(
        RenderInspection.Status.REFUSED, RenderInspection.inspect(site, EMPTY_PLAN).status());
    Files.delete(marker);
    Files.writeString(index, original.replace(EMPTY_PLAN, PLAN));
    assertEquals(
        RenderInspection.Status.MALFORMED, RenderInspection.inspect(site, EMPTY_PLAN).status());
    Files.writeString(index, original.replace("{\"images\":", "{\"future\":true,\"images\":"));
    assertEquals(
        RenderInspection.Status.UNSUPPORTED, RenderInspection.inspect(site, EMPTY_PLAN).status());
    Files.writeString(
        index, original.replace("\"before\"", "\"change\"").replace("\"iso\"", "\"top\""));
    assertEquals(
        RenderInspection.Status.MALFORMED, RenderInspection.inspect(site, EMPTY_PLAN).status());
    Files.writeString(index, "[".repeat(33) + "]".repeat(33));
    assertEquals(
        RenderInspection.Status.REFUSED, RenderInspection.inspect(site, EMPTY_PLAN).status());
    Files.writeString(index, " ".repeat(1_048_577));
    assertEquals(
        RenderInspection.Status.REFUSED, RenderInspection.inspect(site, EMPTY_PLAN).status());
  }

  @Test
  void handlesLoneLockAndRefusesSymlinks() throws Exception {
    Path dir = Files.createDirectories(site.resolve(".ae/plans").resolve(PLAN).resolve("renders"));
    Files.createFile(dir.resolve(".lock"));
    assertEquals(RenderInspection.Status.ABSENT, RenderInspection.inspect(site, PLAN).status());
    Files.createSymbolicLink(dir.resolve("renders.json"), dir.resolve(".lock"));
    assertEquals(RenderInspection.Status.REFUSED, RenderInspection.inspect(site, PLAN).status());
  }

  @Test
  void boundsMissingIndexDirectoryScan() throws Exception {
    Path dir = Files.createDirectories(site.resolve(".ae/plans").resolve(PLAN).resolve("renders"));
    for (int i = 0; i <= 10_000; i++) Files.createFile(dir.resolve("file" + i));
    assertEquals(RenderInspection.Status.REFUSED, RenderInspection.inspect(site, PLAN).status());
  }
}
