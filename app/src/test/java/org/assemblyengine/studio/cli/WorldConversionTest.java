package org.assemblyengine.studio.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeout;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import org.assemblyengine.studio.artifacts.ConversionPreview;
import org.assemblyengine.studio.artifacts.ConversionPreview.Finding;
import org.assemblyengine.studio.artifacts.ConversionPreview.Operation;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.settings.SiteStateStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorldConversionTest {
  private static final String INSPECT = "world inspect --json";
  private static final String PREVIEW = "world convert --assembly bay --preview --json";
  private static final String ENGINE =
      "\"engine\":{\"features\":[],\"read\":[2],\"write\":[2]},\"features\":[]";
  private static final String SITE =
      "{\"assemblies\":[],"
          + ENGINE
          + ",\"kind\":\"convertible\",\"operation\":null,\"path\":\"site.ae\","
          + "\"reason\":\"Convert first.\",\"settlement\":null,\"world\":\"hall\"}\n";
  private static final String INTERRUPTED =
      "{\"assemblies\":[],"
          + ENGINE
          + ",\"kind\":\"interrupted\",\"operation\":\"convert\",\"path\":\".ae-conversion\","
          + "\"reason\":\"Interrupted.\",\"settlement\":\"ae world recover\",\"world\":null}\n";
  private static final String WORLD =
      "{\"assemblies\":[{\"bounds\":{\"max\":[15,15,15],\"min\":[0,-1,0]},"
          + "\"dimension\":\"minecraft:overworld\",\"name\":\"bay\"}],"
          + ENGINE
          + ",\"kind\":\"world\",\"operation\":null,\"path\":\"world.ae\",\"reason\":null,"
          + "\"settlement\":null,\"world\":\"hall\"}\n";

  @TempDir Path temp;
  private Path root;
  private Path log;
  private Path response;
  private Path inspection;
  private Path report;
  private String preview;
  private final List<WorldConversion.Layout> reopened = new ArrayList<>();
  private List<Finding> external = List.of();
  private boolean closed;
  private boolean shutdownFailed;
  private WorldConversion conversion;

  @BeforeEach
  void prepare() throws IOException {
    root = Files.createDirectory(temp.toRealPath().resolve("hall"));
    Files.writeString(root.resolve("site.ae"), "site hall {}");
    log = Files.createFile(root.resolve("log"));
    inspection = Files.writeString(root.resolve("inspection"), SITE);
    report =
        Files.writeString(
            root.resolve("report"), "{\"reason\":\"Changed.\",\"status\":\"refused\"}\n");
    preview =
        """
        {"archive":{"bytes":100,"path":".ae-world/legacy/archive"},"assembly":"bay",\
        "block_writes":0,"create":["world.ae"],"dimension":"minecraft:overworld","format":2,\
        "inputs":{"data":null,"site.ae":"sha256:%s"},"moves":[["site.ae","bay/assembly.ae"]],\
        "names":{"door":"bay/door"},"operation":"convert",\
        "outputs":{"ownership":"index","plans":"plans","receipts":"receipts","reviews":"reviews",\
        "snapshots":"snapshots","solves":"bay/data/solved"},\
        "plan":{"confirmations":null,"disowned":null,"releases":null,"status":"unavailable","writes":null},\
        "refusals":[],"remove":[],"root":%s,"server_changes":false,"unchanged":["data"],\
        "undo":"Ends at the first edit.","warnings":[{"path":"site.ae","reason":"Keep a copy."}],"world":"hall"}\
        """
            .formatted("0".repeat(64), Json.encode(root.toString()));
    response = Files.writeString(root.resolve("response"), envelope(preview, 101));
    var executable =
        Files.writeString(
            temp.resolve("ae"),
            """
            #!/bin/sh
            test "$LC_ALL" = C || exit 2
            echo "$*" >> log
            case "$*" in
              'world inspect --json') cat inspection ;;
              *' --preview --json') cat response ;;
              *) echo 'entries 1 of 2' >&2
                 if test -f converted; then
                   mv converted inspection
                   mv site.ae world.ae
                   mv new-store .ae-world
                 fi
                 cat report
                 test ! -f refusal || exit 1 ;;
            esac
            """);
    assertTrue(executable.toFile().setExecutable(true));
    conversion =
        new WorldConversion(
            new Engine(executable),
            root,
            new MutationRuns(),
            new WorldConversion.Session() {
              public void closeAndWait(Path selected) throws IOException {
                assertEquals(root, selected);
                assertFalse(closed);
                if (shutdownFailed) throw new IOException("Serve may still be running.");
                closed = true;
              }

              public List<Finding> refusals(Path selected) {
                assertTrue(closed);
                return external;
              }

              public void reopen(WorldConversion.Layout layout, WorldInspection.Result current) {
                assertTrue(closed);
                reopened.add(layout);
                closed = false;
              }
            });
  }

  private static String envelope(String preview, long free) {
    try {
      var hash =
          MessageDigest.getInstance("SHA-256").digest(preview.getBytes(StandardCharsets.UTF_8));
      return "{\"client_refusals\":[],\"fingerprint\":\"sha256:"
          + HexFormat.of().formatHex(hash)
          + "\",\"free_bytes\":"
          + free
          + ",\"preview\":"
          + preview
          + ",\"server\":[\"local\"]}\n";
    } catch (NoSuchAlgorithmException impossible) {
      throw new AssertionError(impossible);
    }
  }

  @Test
  void reservedAssemblyNamesStopConversionBeforeClosingOrInspecting() throws IOException {
    for (var name : List.of("shared", "index", "receipts"))
      assertThrows(IllegalArgumentException.class, () -> conversion.convert(name));
    assertFalse(closed);
    assertTrue(Files.readAllLines(log).isEmpty());
    assertTrue(reopened.isEmpty());
  }

  @Test
  void shutdownFailureDoesNotInspectOrReopenOverALiveWriter() throws IOException {
    shutdownFailed = true;
    assertThrows(IOException.class, () -> conversion.convert("bay"));
    assertTrue(Files.readAllLines(log).isEmpty());
    assertTrue(reopened.isEmpty());
    shutdownFailed = false;
    conversion.convert("bay").close();
    assertEquals(List.of(new WorldConversion.Layout(root, "hall", null)), reopened);
  }

  @Test
  void ordinarySubmissionCannotRunTheDisplayedCommandAfterCancellationOrRefusal()
      throws IOException {
    var cancelled = conversion.convert("bay");
    cancelled.close();
    external = List.of(new Finding("local", "Unfinished apply."));
    try (var blocked = conversion.convert("bay")) {
      assertEquals(external, blocked.refusals());
      for (var invocation : List.of(cancelled.invocation(), blocked.invocation())) {
        var result = new ProcessRunner(1024).run(invocation);
        assertInstanceOf(ProcessRunner.StartupFailure.class, result);
        assertEquals(ProcessRunner.Launch.NOT_LAUNCHED, result.lifecycle().launch());
      }
    }
    assertTrue(Files.readAllLines(log).stream().noneMatch(line -> line.contains("--confirm")));
  }

  @Test
  void cancellationReopensOnlyTheOriginalLayout() throws IOException {
    try (var review = conversion.convert("bay")) {
      var proposal = review.preview().orElseThrow();
      assertEquals(preview, proposal.canonical());
      assertEquals(List.of("local"), proposal.servers());
      assertEquals(List.of(new Finding("site.ae", "Keep a copy.")), proposal.warnings());
      assertEquals(
          List.of(
              "world",
              "convert",
              "--assembly",
              "bay",
              "--confirm",
              proposal.fingerprint(),
              "--json"),
          review.invocation().arguments());
      assertEquals(root, review.invocation().directory());
      assertTrue(closed);
      assertThrows(IOException.class, () -> conversion.convert("bay"));
    }
    assertEquals(List.of(INSPECT, PREVIEW, INSPECT), Files.readAllLines(log));
    assertEquals(List.of(new WorldConversion.Layout(root, "hall", null)), reopened);
  }

  @Test
  void confirmsExactlyOnceAndKeepsEngineRefusalDespiteProgress() throws IOException {
    Files.createFile(root.resolve("refusal"));
    var review = conversion.convert("bay");
    Files.writeString(response, envelope(preview, 100).replace("[\"local\"]", "null"));
    var result = review.confirm().report().orElseThrow();
    assertEquals("refused", result.status());
    assertEquals("Changed.", result.reason());
    assertThrows(IllegalStateException.class, review::confirm);
    assertEquals(
        List.of(
            INSPECT,
            PREVIEW,
            INSPECT,
            PREVIEW,
            String.join(" ", review.invocation().arguments()),
            INSPECT),
        Files.readAllLines(log));
    assertEquals(List.of(new WorldConversion.Layout(root, "hall", null)), reopened);
  }

  @Test
  void rechecksSpaceClientsAndTheFingerprintBeforeLaunching() throws IOException {
    var review = conversion.convert("bay");
    Files.writeString(response, envelope(preview, 99));
    assertTrue(review.confirm().report().isEmpty());
    Files.writeString(response, envelope(preview, 101));
    var next = conversion.convert("bay");
    external = List.of(new Finding("local", "Unfinished apply."));
    assertEquals(external, next.confirm().refusals());
    external = List.of();
    var stale = conversion.convert("bay");
    Files.writeString(response, envelope(preview.replace("Keep a copy.", "Keep two copies."), 101));
    assertThrows(IOException.class, stale::confirm);
    assertEquals(3, reopened.size());
    assertTrue(Files.readAllLines(log).stream().noneMatch(line -> line.contains("--confirm")));
  }

  @Test
  void rejectsMalformedOrMismatchedPreviewsEvenWithARecomputedDigest() {
    var valid = envelope(preview, 101);
    for (var bad :
        List.of(
            valid.stripTrailing(),
            valid + "\n",
            valid.replace("sha256:", "SHA256:"),
            valid.replace("101", " 101"),
            envelope(preview.replace("bay", "another"), 101),
            envelope(preview.replace("convert", "undo"), 101),
            envelope(preview.replace("hall", "another"), 101),
            envelope(preview.replace("\"server_changes\":false", "\"server_changes\":true"), 101),
            envelope(preview.replace("\"format\":2", "\"format\":2,\"format\":2"), 101))) {
      assertThrows(
          IllegalArgumentException.class,
          () -> ConversionPreview.read(bad, 0, root, Operation.CONVERT, "bay"));
    }
    var refused =
        envelope(
            preview.replace(
                "\"refusals\":[]", "\"refusals\":[{\"path\":\"site.ae\",\"reason\":\"Busy.\"}]"),
            101);
    assertThrows(
        IllegalArgumentException.class,
        () -> ConversionPreview.read(refused, 0, root, Operation.CONVERT, "bay"));
    assertEquals(
        List.of(new Finding("site.ae", "Busy.")),
        ConversionPreview.read(refused, 1, root, Operation.CONVERT, "bay").refusals());
  }

  @Test
  void recoveryNeedsAnInterruptionAndDoesNotOpenAnUnsettledRoot() throws IOException {
    assertThrows(IOException.class, conversion::recover);
    Files.createFile(root.resolve(".ae-conversion"));
    Files.writeString(inspection, INTERRUPTED.replace("\"convert\"", "null"));
    Files.writeString(report, "{\"reason\":\"Recovered.\",\"status\":\"recovered\"}\n");
    var review = conversion.recover();
    assertInstanceOf(WorldInspection.Interrupted.class, review.inspection());
    assertEquals(List.of("world", "recover", "--json"), review.invocation().arguments());
    assertTrue(review.preview().isEmpty());
    assertEquals("recovered", review.confirm().report().orElseThrow().status());
    assertEquals(1, reopened.size());
    assertTrue(closed);
  }

  @Test
  void conversionReopensTheNewLayoutWithoutOriginalCheckpointPaths() throws IOException {
    Files.createFile(Files.createDirectory(root.resolve("bay")).resolve("assembly.ae"));
    Files.writeString(
        Files.createDirectory(root.resolve("new-store")).resolve("format.json"),
        "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
    // The Engine creates these paths only during confirmation.
    Files.writeString(root.resolve("converted"), WORLD);
    Files.writeString(report, "{\"reason\":\"Ready.\",\"status\":\"converted\"}\n");
    var review = conversion.convert("bay");
    assertEquals("converted", review.confirm().report().orElseThrow().status());
    assertEquals(List.of(new WorldConversion.Layout(root, "hall", "bay")), reopened);
  }

  private void prepareUndo() throws IOException {
    Files.delete(root.resolve("site.ae"));
    Files.createFile(root.resolve("world.ae"));
    Files.createFile(Files.createDirectory(root.resolve("bay")).resolve("assembly.ae"));
    Files.writeString(
        Files.createDirectory(root.resolve(".ae-world")).resolve("format.json"),
        "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
    Files.writeString(inspection, WORLD);
    Files.writeString(response, envelope(preview.replace("convert", "undo"), 101));
  }

  @Test
  void anOpeningPreviewNeedsNoWriterAndIsRememberedOnlyAfterTheNotice() throws IOException {
    prepareUndo();
    var engine = new Engine(temp.resolve("ae"));
    var world =
        assertInstanceOf(WorldInspection.World.class, new WorldInspect().read(engine, root));
    assertFalse(WorldConversion.undoAvailableOnOpen(engine, world), "an original world");
    var converted = convertedWorld(engine);
    var state = SiteStateStore.open(temp.resolve("state"), root);
    assertTrue(state.needsConversionNotice(converted.format()));
    assertTrue(WorldConversion.undoAvailableOnOpen(engine, converted));
    assertTrue(state.needsConversionNotice(converted.format()));
    assertFalse(closed);
    assertTrue(reopened.isEmpty());
    assertEquals(
        List.of(INSPECT, INSPECT, "world undo-conversion --preview --json"),
        Files.readAllLines(log));
    Files.writeString(response, "malformed");
    assertFalse(WorldConversion.undoAvailableOnOpen(engine, converted));
    assertTrue(state.needsConversionNotice(converted.format()));
    state.rememberConversionNotice(converted.format());
    assertFalse(state.needsConversionNotice(converted.format()));
    SiteStateStore.flushWrites().join();
    assertFalse(
        SiteStateStore.open(temp.resolve("state"), root).needsConversionNotice(converted.format()));
  }

  private WorldInspection.World convertedWorld(Engine engine) throws IOException {
    Files.writeString(
        root.resolve(".ae-world/format.json"),
        """
        {"features":[],"format":2,"legacy":{"acceptances":0,"archive":"sha256:%s","assembly":"bay","manifest":null,"plans":{},"receipts":0},"world":"hall"}
        """
            .formatted("0".repeat(64))
            .strip());
    return assertInstanceOf(WorldInspection.World.class, new WorldInspect().read(engine, root));
  }

  @Test
  void aLatePreviewDoesNotHoldUpOpeningOrConsumeTheNotice() throws IOException {
    prepareUndo();
    var engine = new Engine(temp.resolve("ae"));
    var world = convertedWorld(engine);
    var slow = Files.writeString(temp.resolve("slow"), "#!/bin/sh\nsleep 30\ncat response\n");
    assertTrue(slow.toFile().setExecutable(true));
    assertTimeout(
        Duration.ofSeconds(8),
        () -> assertFalse(WorldConversion.undoAvailableOnOpen(new Engine(slow), world)));
    assertTrue(WorldConversion.undoAvailableOnOpen(engine, world));
  }

  @Test
  void undoRequiresSettlementAtBothInspections() throws IOException {
    prepareUndo();
    var pending =
        WORLD
            .replace("world.ae", ".ae-world/.publish-pending")
            .replace("\"operation\":null", "\"operation\":\"publish\"")
            .replace("\"settlement\":null", "\"settlement\":\"ae world settle\"");
    Files.writeString(inspection, pending);
    var failure = assertThrows(IOException.class, conversion::undo);
    assertTrue(failure.getMessage().contains("ae world settle"));
    assertEquals(List.of(INSPECT, INSPECT), Files.readAllLines(log));
    Files.writeString(inspection, WORLD);
    var review = conversion.undo();
    Files.writeString(inspection, pending);
    assertThrows(IOException.class, review::confirm);
    assertEquals(
        List.of(
            INSPECT, INSPECT, INSPECT, "world undo-conversion --preview --json", INSPECT, INSPECT),
        Files.readAllLines(log));
    assertEquals(2, reopened.size());
  }

  @Test
  void undoBindsTheInspectedAssemblyAndReopensItsOwnLayoutOnFailure() throws IOException {
    prepareUndo();
    var review = conversion.undo();
    assertEquals(
        List.of(
            "world",
            "undo-conversion",
            "--confirm",
            review.preview().orElseThrow().fingerprint(),
            "--json"),
        review.invocation().arguments());
    Files.writeString(report, "{\"reason\":\"Changed.\",\"status\":\"converted\"}\n");
    assertThrows(IOException.class, review::confirm);
    assertEquals(List.of(new WorldConversion.Layout(root, "hall", "bay")), reopened);
  }
}
