package org.assemblyengine.studio.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.studio.artifacts.InspectionRecordInspection;
import org.assemblyengine.studio.artifacts.RecordFixtures;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.artifacts.WorldPlanFixtures;
import org.assemblyengine.studio.diagnostics.CapturedLog;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.serve.StaleSolveEvents;
import org.assemblyengine.studio.workspace.command.CommandForm;
import org.assemblyengine.studio.workspace.command.CommandTarget;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorldCommandTest {
  private static final String RECEIPT = "r-000000000001";
  private static final String PLAN = "p-0123456789abcdef";
  private static final String RECORDS = ".ae-world/history/entries";
  private static final String WORLD =
      """
      {"assemblies":[{"bounds":{"max":[15,15,15],"min":[0,-1,0]},"dimension":"minecraft:overworld","name":"bay"}],"engine":{"features":[],"read":[2],"write":[2]},"features":[],"kind":"world","operation":null,"path":"world.ae","reason":null,"settlement":null,"world":"hall"}
      """;
  private static final String PENDING =
      WORLD
          .replace(
              "\"operation\":null,\"path\":\"world.ae\"",
              "\"operation\":\"publish\",\"path\":\".ae-world/.publish-pending\"")
          .replace("\"settlement\":null", "\"settlement\":\"ae world settle\"");

  @TempDir Path temp;
  private Path root, config, log;
  private Engine engine;
  private WorldInspection.World world;

  @BeforeEach
  void prepare() throws Exception {
    temp = temp.toRealPath();
    root = Files.createDirectory(temp.resolve("hall"));
    Files.createFile(root.resolve("world.ae"));
    Files.createFile(Files.createDirectory(root.resolve("bay")).resolve("assembly.ae"));
    Files.writeString(
        Files.createDirectory(root.resolve(".ae-world")).resolve("format.json"),
        "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
    var history = Files.createDirectory(root.resolve(".ae-world/history"));
    var file = RecordFixtures.apply(history, 1, 1).resolve("receipt.json");
    qualify(file, RECEIPT);
    Files.move(history.resolve("receipts"), root.resolve(RECORDS));
    config =
        Files.writeString(
            temp.resolve("servers.json"),
            "{\"sandbox\":{\"key\":\"test-server-key\",\"port\":1,\"sandbox\":true,\"sites\":[\"/site\"]}}");
    log = Files.createFile(root.resolve("log"));
    Files.writeString(root.resolve("inspection"), WORLD);
    var executable =
        Files.writeString(
            temp.resolve("ae"),
            """
            #!/bin/sh
            case "$*" in
              'world inspect --json')
                 if test -f ../replacement; then mv ../replacement ../servers.json; fi
                 if test -f during-inspect; then mv during-inspect "$(cat image-path)"; fi
                 cat inspection ;;
              *) echo "$*" >> log
                 if test -f during-note; then
                   mv during-note "$(cat image-path)"
                   mv new-review "$(cat record-path)"
                 fi
                 cat ../reply
                 if test -d ../result; then
                   mv ../result/manifest.json .ae-world/ownership/manifest.json
                   mv ../result/r-* .ae-world/history/entries/
                 fi
                 if test -f after; then mv after inspection; fi ;;
            esac
            """);
    assertTrue(executable.toFile().setExecutable(true));
    engine = Engine.of(executable);
    world = inspect();
  }

  private void qualify(Path file, String receipt) throws Exception {
    var members = new TreeMap<>(Json.object(Json.parse(Files.readString(file))));
    members.put("world", "hall");
    members.put("assembly", "bay");
    members.put("format", 2L);
    var index = Files.createDirectories(root.resolve(".ae-world/ownership"));
    var manifest =
        """
        {"elements":{},"files":{},"format":2,"next_element":1,"next_role":1,"receipt":"r-000000000001","roles":{},"world":"hall"}
        """
            .strip()
            .replace(RECEIPT, receipt);
    var path = Files.writeString(index.resolve("manifest.json"), manifest);
    // The engine takes this lock whenever it plans, and the file stays.
    Files.write(index.resolve("lock"), new byte[0]);
    var hash = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path));
    members.put("index", Map.of("after", "sha256:" + HexFormat.of().formatHex(hash)));
    Files.writeString(file, Json.encode(members));
  }

  private WorldInspection.World inspect() throws IOException {
    return assertInstanceOf(WorldInspection.World.class, new WorldInspect().read(engine, root));
  }

  private MutationReview rollback() throws MutationReview.ReviewException {
    return MutationReview.captureWorld(
        MutationReview.Mode.ROLLBACK, engine, world, config, "sandbox", RECEIPT);
  }

  @Test
  void cancellationBeforeAndDuringInspectionNeverStartsASolve() throws Exception {
    var script = engine.executable();
    Files.writeString(
        script,
        """
        #!/bin/sh
        if test "$*" = 'world inspect --json'; then
          echo $$ > inspecting
          exec sleep 30
        fi
        echo "$*" >> log
        """);
    var solve = StaleSolve.invocation(script, root, null, null, world).with(engine);
    var early = new StaleSolve();
    early.cancel();
    var stopped = CompletableFuture.supplyAsync(() -> early.run(solve)).get(5, TimeUnit.SECONDS);
    assertInstanceOf(StaleSolveEvents.Cancelled.class, stopped);
    var marker = root.resolve("inspecting");
    assertTrue(Files.notExists(marker));
    var run = new StaleSolve();
    var result = CompletableFuture.supplyAsync(() -> run.run(solve));
    try {
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
      while (!Files.exists(marker) || Files.size(marker) == 0) {
        assertTrue(System.nanoTime() < deadline, "inspection did not start");
        Thread.sleep(10);
      }
      var process =
          ProcessHandle.of(Long.parseLong(Files.readString(marker).strip())).orElseThrow();
      run.cancel();
      var cancelled =
          assertInstanceOf(StaleSolveEvents.Cancelled.class, result.get(5, TimeUnit.SECONDS));
      assertTrue(cancelled.jobs().isEmpty());
      assertTrue(!process.isAlive());
      assertEquals("", Files.readString(log));
    } finally {
      run.cancel();
    }
  }

  @Test
  void replacementDuringInspectionStopsTheReviewedReadBeforeServerAccess() throws Exception {
    var target = rollback().readTarget();
    var reads =
        FetchWorld.invocations(engine, root, config, "sandbox", "minecraft:overworld", "0,0,1,1")
            .stream()
            .map(read -> read.inWorld(world).withReadTarget(target))
            .toList();
    Files.writeString(temp.resolve("replacement"), "{}");
    var child = new FetchWorld(reads).run().children().getFirst();
    assertEquals(RenderBatch.Status.STOPPED, child.status());
    assertTrue(child.report().summary().contains("servers file has changed"));
    assertEquals("{}", Files.readString(config));
    assertEquals("", Files.readString(log));
  }

  @Test
  void fetchOnlyAcceptsTheInspectedWorldStoreAndRechecksBeforeEachRead() throws Exception {
    var reads =
        FetchWorld.invocations(engine, root, config, "sandbox", "minecraft:overworld", "0,0,1,1")
            .stream()
            .map(read -> read.inWorld(world))
            .toList();
    assertThrows(
        IllegalArgumentException.class,
        () -> new FetchWorld(List.of(reads.getFirst(), reads.getLast().inWorld(null))));
    var digest = "a".repeat(64);
    var reply = temp.resolve("reply");
    var events =
        """
        {"event":"started","command":"fetch snapshot","server":"sandbox"}
        {"event":"progress","done":1,"total":1,"path":".ae-world/snapshots/%s.json","reused":false}
        {"event":"finished","path":".ae-world/manifests/%s.json"}
        """
            .formatted(digest, digest);
    Files.writeString(reply, events.replace(".ae-world/snapshots", ".ae/snapshots"));
    assertEquals(
        RenderBatch.Status.STOPPED, new FetchWorld(reads).run().children().getFirst().status());
    Files.writeString(reply, events);
    Files.writeString(root.resolve("after"), PENDING);
    var children = new FetchWorld(reads).run().children();
    assertEquals(
        CommandReport.Fetch.stored(".ae-world/manifests/" + digest + ".json"),
        children.getFirst().report().observation());
    assertEquals(RenderBatch.Status.STOPPED, children.getLast().status());
    assertEquals(2, Files.readAllLines(log).size());
    Files.writeString(root.resolve("inspection"), WORLD);
    Files.writeString(
        reply,
        """
        {"event":"started","command":"fetch registry","server":"sandbox"}
        {"event":"finished","path":".ae-world/registry/%s.json"}
        """
            .formatted(digest));
    assertEquals(
        CommandReport.Fetch.stored(".ae-world/registry/" + digest + ".json"),
        new FetchWorld(reads).resumeRegistry(reads.getLast()).observation());
  }

  @Test
  void renderAndNoteRequireTheCheckedWorldPlanAndExactPublishedPaths() throws Exception {
    var plan = WorldPlanFixtures.current(root);
    var image = ".ae-world/plans/" + plan + "/renders/iso.change.png";
    var render =
        RenderGeneration.invocation(engine.executable(), root, plan, "assets.zip", "iso", "change")
            .with(engine)
            .inWorld(world);
    var reply = temp.resolve("reply");
    var events =
        """
        {"event":"started","command":"render","plan_id":"%s","view":"iso","image":"change"}
        {"event":"finished","findings":[],"path":"%s"}
        """
            .formatted(plan, image);
    Files.writeString(reply, events.replace(".ae-world/plans", ".ae-world/history/legacy/plans"));
    assertTrue(!new RenderGeneration().runOutcome(render).rendered());
    Files.writeString(reply, events);
    assertTrue(new RenderGeneration().runOutcome(render).rendered());
    var historical = image.replace(".ae-world/plans", ".ae-world/history/legacy/plans");
    assertThrows(
        IllegalArgumentException.class,
        () ->
            ReceiptNote.invocation(
                engine.executable(),
                root,
                plan,
                "reader",
                List.of(image, historical),
                false,
                world));
    var wrong =
        ReceiptNote.invocation(
                engine.executable(), root, plan, "reader", List.of(historical), false, world)
            .with(engine);
    assertTrue(new ReceiptNote().run(wrong).summary().contains("selected world plan"));
    assertEquals(2, Files.readAllLines(log).size());
    var note =
        ReceiptNote.invocation(
                engine.executable(), root, plan, "reader", List.of(image), false, world)
            .with(engine);
    Files.writeString(
        reply,
        """
        {"event":"started","command":"receipt note","plan_id":"%s"}
        {"event":"finished","plan_id":"%s","path":".ae-world/reviews/%s.json"}
        """
            .formatted(plan, plan, plan));
    liveApproval(plan, RecordFixtures.id(2), "missing");
    var reviewed =
        new InspectionRecordInspection.Render(
            image,
            InspectionRecordInspection.worldImageFingerprint(world.format(), image).orElseThrow());
    var file = root.resolve(".ae-world/reviews/" + plan + ".json");
    var record = Files.readString(file);
    Files.delete(file);
    assertTrue(new ReceiptNote(List.of(reviewed)).run(note).summary().contains("couldn’t verify"));
    Files.writeString(file, record);
    assertTrue(new ReceiptNote(List.of(reviewed)).run(note).summary().contains("Inspection saved"));
  }

  @Test
  void inspectionNotesRequireTheReviewedBytesBeforeLaunchAndInThePublishedRecord()
      throws Exception {
    var plan = WorldPlanFixtures.current(root);
    liveApproval(plan, RecordFixtures.id(2), "missing");
    var image = ".ae-world/plans/" + plan + "/renders/iso.change.png";
    var record = ".ae-world/reviews/" + plan + ".json";
    Files.writeString(root.resolve("image-path"), image);
    Files.writeString(root.resolve("record-path"), record);
    var reviewed =
        new InspectionRecordInspection.Render(
            image,
            InspectionRecordInspection.worldImageFingerprint(world.format(), image).orElseThrow());
    var note =
        ReceiptNote.invocation(
                engine.executable(), root, plan, "reader", List.of(image), false, world)
            .with(engine);
    Files.writeString(
        temp.resolve("reply"),
        """
        {"event":"started","command":"receipt note","plan_id":"%s"}
        {"event":"finished","plan_id":"%s","path":"%s"}
        """
            .formatted(plan, plan, record));
    Files.writeString(root.resolve("during-inspect"), "switch");
    assertTrue(new ReceiptNote(List.of(reviewed)).run(note).summary().contains("renders changed"));
    assertEquals("", Files.readString(log));
    assertEquals("switch", Files.readString(root.resolve(image)));

    Files.writeString(root.resolve(image), "sample");
    Files.writeString(root.resolve("during-note"), "switch");
    var replacement =
        "sha256:"
            + HexFormat.of()
                .formatHex(
                    MessageDigest.getInstance("SHA-256")
                        .digest(Files.readAllBytes(root.resolve("during-note"))));
    Files.writeString(
        root.resolve("new-review"),
        Files.readString(root.resolve(record)).replace(reviewed.hash(), replacement));
    assertTrue(new ReceiptNote(List.of(reviewed)).run(note).summary().contains("couldn’t verify"));
    assertEquals(1, Files.readAllLines(log).size());
    assertEquals(
        replacement,
        InspectionRecordInspection.inspect(world.format(), plan)
            .record()
            .renders()
            .getFirst()
            .hash());
  }

  @Test
  void reviewsFreezeTheWorldLockButLeaveOutContentNamedStores() throws Exception {
    var lock = Files.writeString(root.resolve("world.lock"), "{}");
    var library = Files.createDirectories(root.resolve(".ae-world/libraries/hash"));
    var file = Files.writeString(library.resolve("piece.ae"), "before");
    var review = rollback();
    assertTrue(review.leavesOut(file));
    assertFalse(review.leavesOut(lock));
    Files.writeString(file, "after");
    assertNull(review.changed());
    Files.writeString(lock, "changed");
    assertEquals(MutationReview.Part.SITE, review.changed());
  }

  @Test
  void applyRunsTheReviewedWorldPlanAndMatchesTheNewEntry() throws Exception {
    apply(null, MutationEvidence.Status.CONSISTENT);
  }

  @Test
  void liveApplyRequiresExactCapturedApproval() throws Exception {
    apply("exact", MutationEvidence.Status.CONSISTENT);
  }

  @Test
  void missingLiveApprovalDisagreesWithReview() throws Exception {
    apply("missing", MutationEvidence.Status.MISMATCH);
  }

  @Test
  void differentLiveApprovalDisagreesWithReview() throws Exception {
    apply("different", MutationEvidence.Status.MISMATCH);
  }

  private void apply(String approval, MutationEvidence.Status status) throws Exception {
    var plan = WorldPlanFixtures.current(root);

    var second = RecordFixtures.id(2);
    var directory = RecordFixtures.apply(temp.resolve("staging"), 2, 1);
    // The stand-in's receipt and request must refer to the exact reviewed plan.
    var receipt = directory.resolve("receipt.json");
    var request = directory.resolve("request.json");
    var text = Files.readString(request).replace(PLAN, plan);
    Files.writeString(request, text);
    var hash = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(request));
    var key = plan + ":" + second;
    var tx =
        MessageDigest.getInstance("SHA-256")
            .digest(key.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    var record = new TreeMap<>(Json.object(Json.parse(Files.readString(receipt))));
    record.put("plan_id", plan);
    record.put("request", "sha256:" + HexFormat.of().formatHex(hash));
    var result = new TreeMap<>(Json.object(record.get("result")));
    result.put("id", "tx-" + HexFormat.of().formatHex(tx));
    result.put("key", key);
    result.put("request", record.get("request"));
    record.put("result", result);
    Files.writeString(receipt, Json.encode(record));
    prepareResult(directory, second);
    if (approval != null) liveApproval(plan, second, approval);
    var review =
        MutationReview.captureWorld(
            MutationReview.Mode.APPLY, engine, world, config, "sandbox", plan);
    assertTrue(review.planManifestFingerprint().isPresent());
    run(
        review,
        """
        {"event":"started","command":"apply","plan_id":"%s","server":"sandbox"}
        {"event":"finished","plan_id":"%s","receipt_id":"%s","path":"%s/%s","cells":1}
        """
            .formatted(plan, plan, second, RECORDS, second),
        status);
  }

  private void liveApproval(String plan, String second, String approval) throws Exception {
    Files.writeString(
        config, Files.readString(config).replace("\"sandbox\":true", "\"sandbox\":false"));
    var image = ".ae-world/plans/" + plan + "/renders/iso.change.png";
    var file = root.resolve(image);
    Files.createDirectories(file.getParent());
    Files.writeString(file, "sample");
    var hash = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file));
    var note =
        """
        {"by":"reader","plan_id":"%s","renders":[{"file":"%s","hash":"sha256:%s"}],"snapshot":"sha256:%s"}
        """
            .formatted(plan, image, HexFormat.of().formatHex(hash), "a".repeat(64))
            .strip();
    Files.writeString(
        Files.createDirectory(root.resolve(".ae-world/reviews")).resolve(plan + ".json"), note);
    var captured = temp.resolve("result").resolve(second).resolve("review.json");
    if (approval.equals("exact")) Files.writeString(captured, note);
    if (approval.equals("different"))
      Files.writeString(captured, note.replace("reader", "another"));
  }

  @Test
  void rollbackRunsWithoutAPlanAndMatchesTheRecordedReversal() throws Exception {
    var staging = temp.resolve("staging");
    RecordFixtures.apply(staging, 1, 1);
    var directory = RecordFixtures.rollback(staging, 2, 1, 1);
    var second = RecordFixtures.id(2);
    prepareResult(directory, second);
    run(
        rollback(),
        """
        {"event":"started","command":"rollback","receipt_id":"r-000000000001","server":"sandbox"}
        {"event":"finished","rolls_back":"r-000000000001","receipt_id":"%s","path":"%s/%s","cells":1}
        """
            .formatted(second, RECORDS, second),
        MutationEvidence.Status.CONSISTENT);
    var target = new CommandTarget(new SiteScope(root, world), RECEIPT, null);
    assertTrue(CommandForm.CHECK.recheck(target).contains("rolled back"));
    var check = CheckEvidence.invocation(engine, root, RECEIPT, "abc").inWorld(world);
    assertNull(new CheckEvidence().run(check).observation());
    assertEquals(1, Files.readAllLines(log).size());
  }

  private void prepareResult(Path directory, String id) throws Exception {
    var result = Files.createDirectory(temp.resolve("result"));
    var manifest = root.resolve(".ae-world/ownership/manifest.json");
    var prior = Files.readString(manifest);
    qualify(directory.resolve("receipt.json"), id);
    Files.move(manifest, result.resolve("manifest.json"));
    Files.writeString(manifest, prior);
    Files.move(directory, result.resolve(id));
  }

  private void run(MutationReview review, String response, MutationEvidence.Status status)
      throws Exception {
    Files.writeString(temp.resolve("reply"), response);
    var run = new MutationRuns().submit(review);
    run.completion().toCompletableFuture().get(20, TimeUnit.SECONDS);
    assertEquals(
        MutationOutcome.Status.REPORTED_SUCCESS, run.outcome().status(), run.outcome().summary());
    assertEquals(String.join(" ", review.arguments()) + "\n", Files.readString(log));
    var evidence = run.evidence().orElseThrow();
    assertEquals(status, evidence.status(), evidence.events().toString());
  }

  @Test
  void pendingWorkBlocksWritesAndAllowsCheck() throws Exception {
    var review = rollback();
    Files.writeString(root.resolve("inspection"), PENDING);
    assertThrows(MutationReview.ReviewException.class, review::revalidate);
    assertThrows(MutationReview.ReviewException.class, this::rollback);
    var dry = ApplyDryRun.invocation(engine, root, config, "sandbox", PLAN).inWorld(world);
    assertNull(new ApplyDryRun().run(dry).observation());
    assertEquals("", Files.readString(log));
    Files.writeString(
        temp.resolve("reply"),
        """
        {"event":"started","command":"check","receipt_id":"r-000000000001","snapshot":"abc"}
        {"event":"finished","receipt_id":"r-000000000001","plan_id":"p-0123456789abcdef","verdict":"landed","not_checked":[]}
        """);
    var check = CheckEvidence.invocation(engine, root, RECEIPT, "abc").inWorld(world);
    var report = new CheckEvidence().run(check);
    assertInstanceOf(CommandReport.Check.class, report.observation(), report.summary());
    assertEquals("--json check " + RECEIPT + " --snapshot abc\n", Files.readString(log));
  }

  @Test
  void rollbackFreezesWorldHistoryWithoutRequiringThePlan() throws Exception {
    var review = rollback();
    assertTrue(
        review.receiptFileFingerprints().containsKey(RECORDS + "/" + RECEIPT + "/receipt.json"));
    assertEquals(
        List.of(
            "--json", "rollback", RECEIPT, "--servers", config.toString(), "--server", "sandbox"),
        review.arguments());
    assertInstanceOf(
        ProcessRunner.StartupFailure.class, new ProcessRunner(1024).run(review.invocation()));
    Files.writeString(root.resolve(RECORDS).resolve(RECEIPT).resolve("request.json"), "changed");
    assertThrows(MutationReview.ReviewException.class, review::revalidate);
    assertEquals("", Files.readString(log));
  }

  @Test
  void settlementRequiresTheSamePendingWorkAndAConfirmedResult() throws Exception {
    Files.writeString(root.resolve("inspection"), PENDING);
    Files.writeString(root.resolve(".ae-world/.publish-pending"), "pending");
    var pending = inspect();
    var stale = new WorldSettlement(engine, pending, config);
    Files.writeString(root.resolve("inspection"), WORLD);
    assertNull(stale.run(stale.invocation()).observation());
    assertEquals("", Files.readString(log));
    Files.writeString(root.resolve("inspection"), PENDING);
    Files.writeString(
        temp.resolve("reply"),
        """
        {"event":"started","command":"world settle"}
        {"event":"finished"}
        """);
    var unconfirmed = new WorldSettlement(engine, pending, config);
    var unverified = new CapturedLog();
    assertNull(unconfirmed.run(unconfirmed.invocation()).observation());
    assertOneLine(unverified, "ae world settle completed, but Studio could not verify the outcome");
    Files.writeString(root.resolve("after"), WORLD);
    var review = new WorldSettlement(engine, pending, config);
    var report = review.run(review.invocation());
    var settled =
        assertInstanceOf(CommandReport.Settled.class, report.observation(), report.summary());
    assertNull(settled.world().pending());
    assertEquals(
        ("--json world settle --servers " + config + "\n").repeat(2), Files.readString(log));
  }

  @Test
  void settlementRefusesChangedPendingBytesAndServerConfiguration() throws Exception {
    Files.writeString(root.resolve("inspection"), PENDING);
    var file = Files.writeString(root.resolve(".ae-world/.publish-pending"), "first");
    var pending = inspect();
    var stale = new WorldSettlement(engine, pending, config);
    Files.writeString(file, "other");
    var refused = new CapturedLog();
    assertNull(stale.run(stale.invocation()).observation());
    assertOneLine(
        refused,
        "ae world settle was refused by Studio: Settlement inputs changed. Review the command"
            + " again.");
    var changed = new WorldSettlement(engine, pending, config);
    Files.writeString(config, Files.readString(config).replace("port\":1", "port\":2"));
    assertNull(changed.run(changed.invocation()).observation());
    var link = Files.createSymbolicLink(temp.resolve("alias"), file);
    assertThrows(IOException.class, () -> new WorldSettlement(engine, pending, link));
    assertEquals("", Files.readString(log));
  }

  private static void assertOneLine(CapturedLog log, String end) throws InterruptedException {
    var entries = log.from(CommandLog.class);
    assertEquals(1, entries.size(), entries::toString);
    assertTrue(entries.getFirst().endsWith(end), entries::toString);
  }

  @Test
  void rollbackRefusalRetainsTheBlockingAssemblyAndPosition() {
    var stream =
        """
        {"event":"started","command":"rollback","receipt_id":"r-000000000001","server":"sandbox"}
        {"event":"refused","findings":[{"code":"AE6007","cause":"blocked","message":"Later claim"}],"blockers":[{"receipt_id":"r-000000000002","assembly":"yard","dimension":"minecraft:overworld","at":[1,2,3],"cause":"support","owners":[],"retained":false}],"undo_first":"r-000000000002"}
        """;
    var result =
        MutationEvents.parse(
            stream,
            OptionalInt.of(1),
            MutationReview.Mode.ROLLBACK,
            RECEIPT,
            "sandbox",
            true,
            RECORDS);
    assertEquals(MutationEvents.Status.REFUSED, result.status());
    assertTrue(result.kept().blockers().contains("yard · minecraft:overworld [1, 2, 3]"));
    assertTrue(result.blockers().contains("Roll back r-000000000002 first."));
  }
}
