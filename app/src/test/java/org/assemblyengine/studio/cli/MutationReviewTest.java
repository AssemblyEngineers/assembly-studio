package org.assemblyengine.studio.cli;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.artifacts.MutationArtifactInspection;
import org.assemblyengine.studio.artifacts.OwnershipIndexInspection;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection;
import org.assemblyengine.studio.diagnostics.CapturedLog;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MutationReviewTest {
  @TempDir Path temp;

  @BeforeEach
  void realTemp() throws Exception {
    temp = temp.toRealPath();
  }

  private static final String RECEIPT = "r-000000000001";

  private MutationReview capture(Path site, Path exe, Path config, MutationReview.Mode mode)
      throws Exception {
    return MutationReview.capture(mode, new Engine(exe), site, config, "sandbox", RECEIPT);
  }

  @Test
  void reviewBindsEngineAndPassesItsEnvironmentToTheCommand() throws Exception {
    Path launcher = temp.resolve("ae");
    Files.writeString(launcher, "stand-in engine");
    assertTrue(launcher.toFile().setExecutable(true));
    var engine = new Engine(launcher);
    Path site = Files.createDirectory(temp.resolve("site"));
    copyTree(Path.of("src/test/resources/ownership-index/merged-claim"), site);
    Path config = temp.resolve("config");
    Files.writeString(
        config,
        "{\"sandbox\":{\"key\":\"mutation-review-secret-token\",\"port\":1,\"sandbox\":true,\"sites\":[\"/site\"]}}");
    var review =
        MutationReview.capture(
            MutationReview.Mode.ROLLBACK, engine, site, config, "sandbox", RECEIPT);
    assertSame(engine, review.invocation().engine());
    assertEquals(engine.executable(), review.executable());
    assertEquals(site, review.invocation().directory());
    assertTrue(review.invocation().preview().contains("Executable: \"" + launcher + "\""));
    assertTrue(review.invocation().preview().contains("Environment: "));
    for (var entry : Engine.ENVIRONMENT.entrySet())
      assertTrue(review.invocation().preview().contains(entry.getKey() + "=" + entry.getValue()));
    assertFalse(review.invocation().preview().contains("mutation-review-secret-token"));
    var invoked = new java.util.concurrent.atomic.AtomicReference<Invocation>();
    var runs =
        new MutationRuns(
            () ->
                new MutationRuns.Command() {
                  public ProcessRunner.Result run(Invocation invocation) {
                    invoked.set(invocation);
                    return new ProcessRunner.Completed("", "", ProcessLifecycleFixtures.exited());
                  }

                  public void cancel() {}
                },
            java.time.Duration.ofSeconds(5));
    runs.submit(review)
        .completion()
        .toCompletableFuture()
        .get(5, java.util.concurrent.TimeUnit.SECONDS);
    assertNotNull(invoked.get());
    assertSame(engine, invoked.get().engine());
    assertEquals(review.invocation(), invoked.get());
  }

  @Test
  void everyModeBindsTheEngineFileAndConsumesChangedReviews() throws Exception {
    Path launcher = temp.resolve("ae");
    Files.writeString(launcher, "stand-in engine");
    assertTrue(launcher.toFile().setExecutable(true));
    var engine = new Engine(launcher);
    Path config = temp.resolve("servers.json");
    Files.writeString(
        config,
        "{\"sandbox\":{\"key\":\"private\",\"port\":1,\"sandbox\":true,\"sites\":[\"/site\"]}}");
    for (var mode : MutationReview.Mode.values()) {
      Path site = Files.createDirectory(temp.resolve("site-" + mode));
      String artifact;
      if (mode == MutationReview.Mode.APPLY) {
        copyTree(
            Path.of("src/test/resources/contracts/plan-directory/one-box/.ae"),
            site.resolve(".ae"));
        artifact = "p-49bcd844612d72ac";
      } else {
        copyTree(Path.of("src/test/resources/ownership-index/merged-claim"), site);
        artifact = RECEIPT;
        if (mode == MutationReview.Mode.ROLLBACK_STAGED) {
          Path receipt = site.resolve("receipts").resolve(RECEIPT).resolve("receipt.json");
          Files.writeString(
              receipt,
              Files.readString(receipt)
                  .replace("\"state\":\"done\"}", "\"stage\":0,\"state\":\"done\"}"));
        }
      }
      var valid = MutationReview.capture(mode, engine, site, config, "sandbox", artifact);
      assertSame(engine, valid.invocation().engine());
      assertDoesNotThrow(valid::revalidate);
      var changed = MutationReview.capture(mode, engine, site, config, "sandbox", artifact);
      Files.writeString(launcher, "modified");
      try {
        assertEquals(
            MutationReview.Failure.CHANGED,
            assertThrows(MutationReview.ReviewException.class, changed::revalidate).reason());
        assertEquals(
            MutationReview.Failure.ALREADY_USED,
            assertThrows(MutationReview.ReviewException.class, changed::revalidate).reason());
      } finally {
        Files.writeString(launcher, "stand-in engine");
      }
    }
  }

  @Test
  void installedEngineJarChangeInvalidatesMutationAndFollowUpRead() throws Exception {
    var runtime = runtimeFixture("stand-in engine");
    Files.writeString(
        runtime.root().resolve(".installed"),
        "{\"revision\":\"" + "a".repeat(40) + "\",\"jars\":[\"cli.jar\"]}");
    var review = runtime.review();
    var target = review.readTarget();
    assertTrue(runtime.matches(target));
    assertNull(review.changed());

    Files.writeString(runtime.root().resolve("lib/cli.jar"), "replacement code");

    assertFalse(runtime.matches(target));
    assertEquals(MutationReview.Part.OUTSIDE, review.changed());
    var runs =
        new MutationRuns(
            () -> {
              throw new AssertionError("A changed runtime must prevent command creation.");
            },
            Duration.ofSeconds(5));
    var outcome = runs.submit(review).completion().toCompletableFuture().get(5, TimeUnit.SECONDS);
    assertEquals(MutationReview.Failure.CHANGED, outcome.reviewFailure());
    assertNull(outcome.process());
  }

  @Test
  void candidateEngineTracksTheJvmImageButIgnoresJdkDocumentation() throws Exception {
    var runtime =
        runtimeFixture(
            """
            #!/bin/sh
            set -- -p "$root/lib/cli.jar" "$@"
            exec "$root/jdk/bin/java" "$@"
            """);
    Files.writeString(runtime.root().resolve("candidate.json"), "{}");
    var review = runtime.review();
    var target = review.readTarget();
    assertTrue(runtime.matches(target));
    var legacy =
        new MutationReview.ReadTarget(
            HexFormat.of()
                .formatHex(
                    MessageDigest.getInstance("SHA-256")
                        .digest(Files.readAllBytes(runtime.launcher()))),
            target.configurationDigest());
    assertFalse(runtime.matches(legacy));

    var legal = Files.createDirectory(runtime.root().resolve("jdk/legal"));
    Files.writeString(legal.resolve("NOTICE"), "outside the launch inventory");
    assertNull(review.changed());
    assertTrue(runtime.matches(target));

    Files.delete(runtime.root().resolve("jdk/lib/modules"));
    assertFalse(runtime.matches(target));
    assertThrows(MutationReview.ReviewException.class, review::revalidate);
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(target, review.readTarget());
      assertThrows(IllegalStateException.class, () -> runtime.matches(target));
    });
  }

  @Test
  void renamedBundledLauncherTracksItsRuntime() throws Exception {
    var installed =
        runtimeFixture(
            """
            #!/bin/sh
            set -- -p "$root/lib/cli.jar" "$@"
            exec "$root/jdk/bin/java" "$@"
            """);
    var launcher = Files.move(installed.launcher(), installed.root().resolve("custom-engine"));
    var runtime = new RuntimeFixture(launcher, installed.site(), installed.config());
    var review = runtime.review();
    var target = review.readTarget();
    assertTrue(runtime.matches(target));
    assertDoesNotThrow(review::revalidate);

    Files.writeString(runtime.root().resolve("lib/cli.jar"), "replacement code");

    assertFalse(runtime.matches(target));
    assertEquals(MutationReview.Part.OUTSIDE, review.changed());
    assertThrows(MutationReview.ReviewException.class, review::revalidate);
  }

  @Test
  void releasedEngineTracksItsLibrariesItsJavaAndItsSecondLauncher() throws Exception {
    var runtime =
        runtimeFixture(
            """
            #!/bin/sh
            exec "$root/libexec/ae-java" "$root/jdk/bin/java" "$root/lib" "$@"
            """);
    var second = Files.createDirectory(runtime.root().resolve("libexec")).resolve("ae-java");
    Files.writeString(second, "second launcher");
    for (var changed :
        List.of(
            second,
            runtime.root().resolve("lib/cli.jar"),
            runtime.root().resolve("jdk/lib/modules"))) {
      var review = runtime.review();
      var target = review.readTarget();
      assertTrue(runtime.matches(target));
      assertDoesNotThrow(review::revalidate);

      Files.writeString(changed, "another version");

      assertFalse(runtime.matches(target), changed.toString());
      assertEquals(MutationReview.Part.OUTSIDE, review.changed());
    }
  }

  @Test
  void externalLauncherKeepsItsExecutableOnlyFingerprint() throws Exception {
    var runtime = runtimeFixture("arbitrary external launcher");
    Files.writeString(runtime.root().resolve("candidate.json"), "{\"unrelated\":true}");
    Files.writeString(runtime.root().resolve(".installed"), "unrelated marker");
    var review = runtime.review();
    var target = review.readTarget();
    Files.writeString(runtime.root().resolve("lib/cli.jar"), "unrelated library change");
    Files.writeString(runtime.root().resolve("jdk/lib/modules"), "unrelated image change");
    assertTrue(runtime.matches(target));
    assertDoesNotThrow(review::revalidate);
  }

  private record RuntimeFixture(Path launcher, Path site, Path config) {
    Path root() {
      return launcher.getParent();
    }

    MutationReview review() throws MutationReview.ReviewException {
      return MutationReview.capture(
          MutationReview.Mode.ROLLBACK, new Engine(launcher), site, config, "sandbox", RECEIPT);
    }

    boolean matches(MutationReview.ReadTarget target) {
      return target.matches(launcher, site, config);
    }
  }

  private RuntimeFixture runtimeFixture(String script) throws Exception {
    var root = Files.createDirectory(temp.resolve("runtime"));
    var launcher = Files.writeString(root.resolve("ae"), script);
    assertTrue(launcher.toFile().setExecutable(true));
    Files.writeString(Files.createDirectory(root.resolve("lib")).resolve("cli.jar"), "code");
    var java =
        Files.writeString(
            Files.createDirectories(root.resolve("jdk/bin")).resolve("java"), "launcher");
    assertTrue(java.toFile().setExecutable(true));
    Files.writeString(Files.createDirectory(root.resolve("jdk/lib")).resolve("modules"), "image");
    var site = Files.createDirectory(temp.resolve("site"));
    copyTree(Path.of("src/test/resources/ownership-index/merged-claim"), site);
    var config =
        Files.writeString(
            temp.resolve("servers.json"),
            "{\"sandbox\":{\"key\":\"local\",\"port\":1,\"sandbox\":true,\"sites\":[\"/site\"]}}");
    return new RuntimeFixture(launcher, site, config);
  }

  @Test
  void refusesRollbackTargetAliasingAnyConfiguredLiveServer() throws Exception {
    Path site = Files.createDirectory(temp.resolve("site"));
    copyTree(Path.of("src/test/resources/ownership-index/merged-claim"), site);
    Path exe = temp.resolve("executable"), config = temp.resolve("config");
    Files.writeString(exe, "fake");
    assertTrue(exe.toFile().setExecutable(true));
    String template =
        "{\"sandbox\":{\"key\":\"privateKey\",\"port\":1234,\"sandbox\":true,\"sites\":[\"/site\"]},"
            + "\"other\":{\"key\":\"otherKey\",\"port\":%d,\"sandbox\":%s,\"sites\":[\"/site\"]}}";
    Files.writeString(config, template.formatted(1234, false));
    for (var mode :
        new MutationReview.Mode[] {
          MutationReview.Mode.ROLLBACK, MutationReview.Mode.ROLLBACK_STAGED
        }) {
      var refused =
          assertThrows(
              MutationReview.ReviewException.class, () -> capture(site, exe, config, mode));
      assertEquals(MutationReview.Failure.INVALID_CONFIGURATION, refused.reason());
      assertFalse(refused.getMessage().contains("privateKey"));
      var log = new CapturedLog();
      MutationReview.logRefusal(mode, refused);
      var entries = log.from(CommandLog.class);
      assertEquals(1, entries.size(), entries::toString);
      assertTrue(
          entries.getFirst().endsWith("ae rollback was refused by Studio: INVALID_CONFIGURATION"),
          entries::toString);
    }
    Files.writeString(config, template.formatted(1235, false));
    assertDoesNotThrow(() -> capture(site, exe, config, MutationReview.Mode.ROLLBACK));
    Files.writeString(config, template.formatted(1234, true));
    assertDoesNotThrow(() -> capture(site, exe, config, MutationReview.Mode.ROLLBACK));
  }

  @Test
  void capturesAndConsumesReviewAndDetectsChanges() throws Exception {
    Path site = Files.createDirectory(temp.resolve("site"));
    copyTree(Path.of("src/test/resources/ownership-index/merged-claim"), site);
    Path target = site.resolve("receipts").resolve(RECEIPT);
    Path exe = temp.resolve("executable");
    Files.writeString(exe, "fake");
    assertTrue(exe.toFile().setExecutable(true));
    Path config = temp.resolve("config");
    Files.writeString(
        config,
        "{\"sandbox\":{\"key\":\"secretToken\",\"port\":1,\"sandbox\":true,\"sites\":[\"/site\"]}}");
    Path receiptFile = target.resolve("receipt.json");
    String originalReceipt = Files.readString(receiptFile);
    Files.writeString(
        receiptFile,
        originalReceipt.replace("\"state\":\"done\"}", "\"stage\":0,\"state\":\"done\"}"));
    var first = capture(site, exe, config, MutationReview.Mode.ROLLBACK_STAGED);
    var targetFiles = first.readTarget();
    assertTrue(targetFiles.matches(exe, site, config));
    assertEquals(
        java.util.List.of(
            "--json",
            "rollback",
            "--stage",
            RECEIPT,
            "--servers",
            config.toString(),
            "--server",
            "sandbox"),
        first.arguments());
    assertFalse(first.toString().contains("secretToken"));
    assertTrue(first.planMetadata().isEmpty());
    assertEquals(0, first.receiptMetadata().orElseThrow().stage().orElseThrow());
    first.revalidate();
    Files.writeString(config, Files.readString(config) + "\n");
    assertFalse(targetFiles.matches(exe, site, config));
    assertEquals(
        MutationReview.Failure.ALREADY_USED,
        assertThrows(MutationReview.ReviewException.class, first::revalidate).reason());
    Files.writeString(receiptFile, originalReceipt);
    var changed = capture(site, exe, config, MutationReview.Mode.ROLLBACK);
    assertEquals(
        java.util.List.of(
            "--json", "rollback", RECEIPT, "--servers", config.toString(), "--server", "sandbox"),
        changed.arguments());
    Files.createDirectory(site.resolve("new-empty-directory"));
    assertEquals(
        MutationReview.Failure.CHANGED,
        assertThrows(MutationReview.ReviewException.class, changed::revalidate).reason());
    var configChanged = capture(site, exe, config, MutationReview.Mode.ROLLBACK);
    Files.writeString(config, Files.readString(config).replace("secretToken", "otherSecret"));
    assertEquals(
        MutationReview.Failure.CHANGED,
        assertThrows(MutationReview.ReviewException.class, configChanged::revalidate).reason());
  }

  @Test
  void rejectsLiveReviewAndUnstagedRollbackButAllowsStagedNamedRolledBack() throws Exception {
    Path site = Files.createDirectory(temp.resolve("site"));
    Path target = site.resolve("receipts").resolve(RECEIPT);
    copyTree(Path.of("src/test/resources/ownership-index/unmerged"), site);
    Path exe = temp.resolve("executable"), config = temp.resolve("config");
    Files.writeString(exe, "fake");
    assertTrue(exe.toFile().setExecutable(true));
    Files.writeString(
        config,
        "{\"sandbox\":{\"key\":\"secretToken\",\"port\":1,\"sandbox\":true,\"sites\":[\"/site\"]}}");
    assertEquals(
        MutationReview.Failure.INVALID_ARTIFACT,
        assertThrows(
                MutationReview.ReviewException.class,
                () -> capture(site, exe, config, MutationReview.Mode.ROLLBACK_STAGED))
            .reason());
    Path receipt = target.resolve("receipt.json");
    String text = Files.readString(receipt);
    Files.writeString(
        receipt,
        text.replace("\"state\":\"rolled_back\"}", "\"stage\":0,\"state\":\"rolled_back\"}"));
    assertTrue(
        capture(site, exe, config, MutationReview.Mode.ROLLBACK_STAGED)
            .receiptMetadata()
            .orElseThrow()
            .stage()
            .isPresent());
    assertEquals(
        MutationReview.Failure.INVALID_ARTIFACT,
        assertThrows(
                MutationReview.ReviewException.class,
                () -> capture(site, exe, config, MutationReview.Mode.ROLLBACK))
            .reason());
    Files.writeString(target.resolve("review.json"), "{}");
    var error =
        assertThrows(
            MutationReview.ReviewException.class,
            () -> capture(site, exe, config, MutationReview.Mode.ROLLBACK_STAGED));
    assertEquals(MutationReview.Failure.INVALID_ARTIFACT, error.reason());
    assertFalse(error.toString().contains("secretToken"));
  }

  @Test
  void completedStoreRollbackBlocksAnOtherwiseEligibleIndividualRollback() throws Exception {
    Path site = Files.createDirectory(temp.resolve("site"));
    copyTree(Path.of("src/test/resources/ownership-index/unmerged"), site);
    Path applyReceipt = site.resolve("receipts/r-000000000001/receipt.json");
    Files.writeString(
        applyReceipt,
        Files.readString(applyReceipt).replace("\"state\":\"rolled_back\"", "\"state\":\"done\""));
    Path exe = temp.resolve("executable"), config = temp.resolve("config");
    Files.writeString(exe, "fake");
    assertTrue(exe.toFile().setExecutable(true));
    Files.writeString(
        config,
        "{\"sandbox\":{\"key\":\"secretToken\",\"port\":1,\"sandbox\":true,\"sites\":[\"/site\"]}}");

    var metadata = MutationArtifactInspection.receipt(site, "r-000000000001");
    assertTrue(metadata.available(), metadata.refusal());
    assertFalse(metadata.metadata().rejectsIndividualRollback());
    var store = ReceiptStoreInspection.inspect(site);
    assertEquals(ReceiptStoreInspection.Status.RECORDED, store.status(), store.reason());
    var error =
        assertThrows(
            MutationReview.ReviewException.class,
            () -> capture(site, exe, config, MutationReview.Mode.ROLLBACK));
    assertEquals(MutationReview.Failure.INVALID_ARTIFACT, error.reason());
  }

  @Test
  void stagedRollbackIsBlockedByReviewOnAnotherDoneStage() throws Exception {
    Path site = Files.createDirectory(temp.resolve("site"));
    copyTree(Path.of("src/test/resources/ownership-index/unmerged"), site);
    Path namedReceipt = site.resolve("receipts/r-000000000001/receipt.json");
    Files.writeString(
        namedReceipt,
        Files.readString(namedReceipt)
            .replace("\"server\":\"sandbox\"", "\"server\":\"sandbox\",\"stage\":0"));
    cloneReceipt(site, "r-000000000001", "r-000000000003", 1L);
    cloneReceipt(site, "r-000000000001", "r-000000000004", 2L);
    Files.writeString(site.resolve("receipts/r-000000000003/review.json"), "{}");
    Path exe = temp.resolve("executable"), config = temp.resolve("config");
    Files.writeString(exe, "fake");
    assertTrue(exe.toFile().setExecutable(true));
    Files.writeString(
        config,
        "{\"sandbox\":{\"key\":\"secretToken\",\"port\":1,\"sandbox\":true,\"sites\":[\"/site\"]}}");

    var metadata = MutationArtifactInspection.receipt(site, "r-000000000001");
    assertTrue(metadata.available(), metadata.refusal());
    assertFalse(metadata.metadata().rejectsStagedRollback());
    var store = ReceiptStoreInspection.inspect(site);
    assertEquals(ReceiptStoreInspection.Status.RECORDED, store.status(), store.reason());
    var error =
        assertThrows(
            MutationReview.ReviewException.class,
            () -> capture(site, exe, config, MutationReview.Mode.ROLLBACK_STAGED));
    assertEquals(MutationReview.Failure.INVALID_ARTIFACT, error.reason());
  }

  @Test
  void refusesMissingCorruptAndPendingOwnershipIndexForRecordedReceipts() throws Exception {
    Path exe = temp.resolve("executable"), config = temp.resolve("config");
    Files.writeString(exe, "fake");
    assertTrue(exe.toFile().setExecutable(true));
    Files.writeString(
        config,
        "{\"sandbox\":{\"key\":\"secretToken\",\"port\":1,\"sandbox\":true,\"sites\":[\"/site\"]}}");
    Path fixture = Path.of("src/test/resources/ownership-index/unmerged");

    Path missing = Files.createDirectory(temp.resolve("missing-index"));
    copyTree(fixture.resolve("receipts"), missing.resolve("receipts"));
    addStageToNamedReceipt(missing);
    assertIndexRefusal(missing, exe, config, MutationReview.Failure.INVALID_ARTIFACT);

    Path corrupt = Files.createDirectory(temp.resolve("corrupt-index"));
    copyTree(fixture, corrupt);
    addStageToNamedReceipt(corrupt);
    Files.writeString(corrupt.resolve("index/manifest.json"), "{}");
    assertIndexRefusal(corrupt, exe, config, MutationReview.Failure.INVALID_ARTIFACT);

    Path pending = Files.createDirectory(temp.resolve("pending-index"));
    copyTree(fixture, pending);
    addStageToNamedReceipt(pending);
    Path pendingMarker =
        Files.createDirectories(pending.resolve(".ae/index")).resolve("pending.json");
    Files.writeString(pendingMarker, "{}");
    var store = ReceiptStoreInspection.inspect(pending);
    assertEquals(ReceiptStoreInspection.Status.RECORDED, store.status(), store.reason());
    assertTrue(store.pendingIndex());
    assertEquals(
        OwnershipIndexInspection.Status.REFUSED,
        OwnershipIndexInspection.inspect(pending, store.acceptedReceipts().orElseThrow()).status());
    var refused =
        assertThrows(
            MutationReview.ReviewException.class,
            () -> capture(pending, exe, config, MutationReview.Mode.ROLLBACK_STAGED));
    assertEquals(MutationReview.Failure.RECONCILIATION_REQUIRED, refused.reason());
  }

  private void assertIndexRefusal(Path site, Path exe, Path config, MutationReview.Failure expected)
      throws Exception {
    var store = ReceiptStoreInspection.inspect(site);
    assertEquals(ReceiptStoreInspection.Status.RECORDED, store.status(), store.reason());
    assertEquals(
        OwnershipIndexInspection.Status.REFUSED,
        OwnershipIndexInspection.inspect(site, store.acceptedReceipts().orElseThrow()).status());
    var refused =
        assertThrows(
            MutationReview.ReviewException.class,
            () -> capture(site, exe, config, MutationReview.Mode.ROLLBACK_STAGED));
    assertEquals(expected, refused.reason());
  }

  private void addStageToNamedReceipt(Path site) throws Exception {
    Path receipt = site.resolve("receipts/r-000000000001/receipt.json");
    String text = Files.readString(receipt);
    Files.writeString(
        receipt, text.replace("\"server\":\"sandbox\"", "\"server\":\"sandbox\",\"stage\":0"));
  }

  private void cloneReceipt(Path site, String source, String target, long stage) throws Exception {
    Path original = site.resolve("receipts").resolve(source);
    Path directory = site.resolve("receipts").resolve(target);
    Files.createDirectory(directory);
    String planId = "p-49bcd844612d72ac";
    String previousKey = planId + ":" + source;
    String nextKey = planId + ":" + target;
    String request = Files.readString(original.resolve("request.json"));
    String updatedRequest =
        request.replace("\"key\":\"" + previousKey + "\"", "\"key\":\"" + nextKey + "\"");
    String previousHash = "sha256:" + hash(request);
    String nextHash = "sha256:" + hash(updatedRequest);
    Files.writeString(directory.resolve("request.json"), updatedRequest);
    String receipt = Files.readString(original.resolve("receipt.json"));
    String updatedReceipt =
        receipt
            .replace("\"receipt_id\":\"" + source + "\"", "\"receipt_id\":\"" + target + "\"")
            .replace("\"request\":\"" + previousHash + "\"", "\"request\":\"" + nextHash + "\"")
            .replace("\"key\":\"" + previousKey + "\"", "\"key\":\"" + nextKey + "\"")
            .replace(
                "\"id\":\"tx-" + hash(previousKey) + "\"", "\"id\":\"tx-" + hash(nextKey) + "\"")
            .replace("\"stage\":0", "\"stage\":" + stage)
            .replace("\"state\":\"rolled_back\"", "\"state\":\"done\"");
    Files.writeString(directory.resolve("receipt.json"), updatedReceipt);
  }

  private String hash(String text) throws Exception {
    return HexFormat.of()
        .formatHex(
            MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
  }

  @Test
  void refusesUnresolvedStoreWorkBeforePreparingAnotherWorldCommand() throws Exception {
    Path site = Files.createDirectory(temp.resolve("site"));
    copyTree(
        Path.of("src/test/resources/contracts/plan-directory/one-box/.ae"), site.resolve(".ae"));
    copyTree(
        Path.of("src/test/resources/contracts/receipt-store/prepared/receipts"),
        site.resolve("receipts"));
    Path exe = temp.resolve("executable"), config = temp.resolve("config");
    Files.writeString(exe, "fake");
    assertTrue(exe.toFile().setExecutable(true));
    Files.writeString(
        config,
        "{\"sandbox\":{\"key\":\"secretToken\",\"port\":1,\"sandbox\":true,\"sites\":[\"/site\"]}}");
    var error =
        assertThrows(
            MutationReview.ReviewException.class,
            () ->
                MutationReview.capture(
                    MutationReview.Mode.APPLY,
                    new Engine(exe),
                    site,
                    config,
                    "sandbox",
                    "p-49bcd844612d72ac"));
    assertEquals(MutationReview.Failure.RECONCILIATION_REQUIRED, error.reason());
    try (var paths = Files.walk(site.resolve("receipts"))) {
      for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList())
        Files.delete(path);
    }
    Path index = Files.createDirectories(site.resolve(".ae/index"));
    Files.writeString(index.resolve("pending.json"), "{}");
    var pending =
        assertThrows(
            MutationReview.ReviewException.class,
            () ->
                MutationReview.capture(
                    MutationReview.Mode.APPLY,
                    new Engine(exe),
                    site,
                    config,
                    "sandbox",
                    "p-49bcd844612d72ac"));
    assertEquals(MutationReview.Failure.RECONCILIATION_REQUIRED, pending.reason());
    Files.delete(index.resolve("pending.json"));
    var accepted =
        MutationReview.capture(
            MutationReview.Mode.APPLY,
            new Engine(exe),
            site,
            config,
            "sandbox",
            "p-49bcd844612d72ac");
    assertTrue(accepted.receiptStore().receipts().isEmpty());
    Files.createDirectories(site.resolve("receipts/r-000000000002"));
    var malformed =
        assertThrows(
            MutationReview.ReviewException.class,
            () ->
                MutationReview.capture(
                    MutationReview.Mode.APPLY,
                    new Engine(exe),
                    site,
                    config,
                    "sandbox",
                    "p-49bcd844612d72ac"));
    assertEquals(MutationReview.Failure.INVALID_ARTIFACT, malformed.reason());
    assertEquals(
        MutationReview.Failure.CHANGED,
        assertThrows(MutationReview.ReviewException.class, accepted::revalidate).reason());
  }

  @Test
  void rejectsInspectedBlockingPlan() throws Exception {
    Path site = Files.createDirectory(temp.resolve("site"));
    Path plans = site.resolve(".ae/plans");
    copyTree(Path.of("src/test/resources/contracts/plan-directory/one-box/.ae/plans"), plans);
    String originalId = "p-49bcd844612d72ac";
    Path directory = plans.resolve(originalId);
    Path manifest = directory.resolve("manifest.json");
    String text = Files.readString(manifest).replace("\"blocking\":false", "\"blocking\":true");
    String identity =
        text.substring(0, text.indexOf(",\"info\":"))
            + text.substring(text.indexOf(",\"model\":"), text.indexOf(",\"plan_id\":"))
            + text.substring(text.indexOf(",\"roles\":"));
    String id =
        "p-"
            + java.util.HexFormat.of()
                .formatHex(
                    java.security.MessageDigest.getInstance("SHA-256")
                        .digest(identity.getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                .substring(0, 16);
    Files.writeString(manifest, text.replace(originalId, id));
    Files.move(directory, plans.resolve(id));
    var inspection = org.assemblyengine.studio.artifacts.MutationArtifactInspection.plan(site, id);
    assertTrue(inspection.available(), inspection.refusal());
    assertTrue(inspection.metadata().blocking());
    Path exe = temp.resolve("executable"), config = temp.resolve("config");
    Files.writeString(exe, "fake");
    assertTrue(exe.toFile().setExecutable(true));
    Files.writeString(
        config,
        "{\"sandbox\":{\"key\":\"secretToken\",\"port\":1,\"sandbox\":true,\"sites\":[\"/site\"]}}");
    var error =
        assertThrows(
            MutationReview.ReviewException.class,
            () ->
                MutationReview.capture(
                    MutationReview.Mode.APPLY, new Engine(exe), site, config, "sandbox", id));
    assertEquals(MutationReview.Failure.INVALID_ARTIFACT, error.reason());
    assertFalse(error.toString().contains("secretToken"));
  }

  @Test
  void rejectsInvalidInputsWithoutLeakingCredentials() throws Exception {
    var error =
        assertThrows(
            MutationReview.ReviewException.class,
            () ->
                MutationReview.capture(
                    MutationReview.Mode.APPLY,
                    new Engine(temp.resolve("exe")),
                    temp,
                    temp.resolve("config"),
                    "sandbox",
                    "p-123"));
    assertEquals(MutationReview.Failure.INVALID_INPUT, error.reason());
    assertNull(error.getCause());
  }

  private void copyTree(Path source, Path target) throws Exception {
    try (var paths = Files.walk(source)) {
      for (Path path : paths.toList()) {
        Path dest = target.resolve(source.relativize(path).toString());
        if (Files.isDirectory(path)) Files.createDirectories(dest);
        else Files.copy(path, dest);
      }
    }
  }

  @Test
  void applyAndEachInputChangeInvalidateReview() throws Exception {
    Path site = Files.createDirectory(temp.resolve("site"));
    copyTree(
        Path.of("src/test/resources/contracts/plan-directory/one-box/.ae"), site.resolve(".ae"));
    Path exe = temp.resolve("executable");
    Files.writeString(exe, "fake");
    assertTrue(exe.toFile().setExecutable(true));
    Path config = temp.resolve("config");
    Files.writeString(
        config,
        "{\"sandbox\":{\"key\":\"secretToken\",\"port\":1,\"sandbox\":true,\"sites\":[\"/site\"]}}");
    String plan = "p-49bcd844612d72ac";
    var review =
        MutationReview.capture(
            MutationReview.Mode.APPLY, new Engine(exe), site, config, "sandbox", plan);
    assertEquals(
        java.util.List.of(
            "--json", "apply", plan, "--servers", config.toString(), "--server", "sandbox"),
        review.arguments());
    assertFalse(review.server().toString().contains("secretToken"));
    assertEquals(256, review.planMetadata().orElseThrow().cells());
    assertTrue(review.receiptMetadata().isEmpty());
    Files.writeString(exe, "changed");
    assertEquals(
        MutationReview.Failure.CHANGED,
        assertThrows(MutationReview.ReviewException.class, review::revalidate).reason());
    assertEquals(
        MutationReview.Failure.ALREADY_USED,
        assertThrows(MutationReview.ReviewException.class, review::revalidate).reason());
    var added =
        MutationReview.capture(
            MutationReview.Mode.APPLY, new Engine(exe), site, config, "sandbox", plan);
    Path extra = site.resolve("extra");
    Files.writeString(extra, "new");
    assertEquals(
        MutationReview.Failure.CHANGED,
        assertThrows(MutationReview.ReviewException.class, added::revalidate).reason());
    var removed =
        MutationReview.capture(
            MutationReview.Mode.APPLY, new Engine(exe), site, config, "sandbox", plan);
    Files.delete(extra);
    assertEquals(
        MutationReview.Failure.CHANGED,
        assertThrows(MutationReview.ReviewException.class, removed::revalidate).reason());
    Files.writeString(site.resolve("note"), "before");
    var edited =
        MutationReview.capture(
            MutationReview.Mode.APPLY, new Engine(exe), site, config, "sandbox", plan);
    Files.writeString(site.resolve("note"), "after");
    assertEquals(
        MutationReview.Failure.CHANGED,
        assertThrows(MutationReview.ReviewException.class, edited::revalidate).reason());
    Files.delete(site.resolve("note"));
    Path link = site.resolve("link");
    Files.createSymbolicLink(link, exe);
    assertEquals(
        MutationReview.Failure.LINK,
        assertThrows(
                MutationReview.ReviewException.class,
                () ->
                    MutationReview.capture(
                        MutationReview.Mode.APPLY, new Engine(exe), site, config, "sandbox", plan))
            .reason());
  }

  @Test
  void rejectsOversizedConfigAndNonSandboxRollback() throws Exception {
    Path site = Files.createDirectory(temp.resolve("site")),
        exe = temp.resolve("exe"),
        config = temp.resolve("config");
    Files.writeString(exe, "fake");
    assertTrue(exe.toFile().setExecutable(true));
    Files.write(config, new byte[1024 * 1024 + 1]);
    assertEquals(
        MutationReview.Failure.LIMIT,
        assertThrows(
                MutationReview.ReviewException.class,
                () ->
                    MutationReview.capture(
                        MutationReview.Mode.ROLLBACK,
                        new Engine(exe),
                        site,
                        config,
                        "sandbox",
                        RECEIPT))
            .reason());
    Files.writeString(
        config,
        "{\"sandbox\":{\"key\":\"secretToken\",\"port\":1,\"sandbox\":false,\"sites\":[\"/site\"]}}");
    var error =
        assertThrows(
            MutationReview.ReviewException.class,
            () ->
                MutationReview.capture(
                    MutationReview.Mode.ROLLBACK,
                    new Engine(exe),
                    site,
                    config,
                    "sandbox",
                    RECEIPT));
    assertEquals(MutationReview.Failure.INVALID_CONFIGURATION, error.reason());
    assertFalse(error.toString().contains("secretToken"));
  }

  @Test
  void rejectsDeepAndOversizedSiteAndExecutable() throws Exception {
    Path site = Files.createDirectory(temp.resolve("site"));
    Path exe = temp.resolve("exe"), config = temp.resolve("config");
    Files.writeString(exe, "fake");
    assertTrue(exe.toFile().setExecutable(true));
    Files.writeString(
        config,
        "{\"sandbox\":{\"key\":\"secretToken\",\"port\":1,\"sandbox\":true,\"sites\":[\"/site\"]}}");
    Path deep = site;
    for (int i = 0; i < 130; i++) deep = Files.createDirectory(deep.resolve("d"));
    var tooDeep =
        assertThrows(
            MutationReview.ReviewException.class,
            () -> capture(site, exe, config, MutationReview.Mode.ROLLBACK));
    assertEquals(MutationReview.Failure.LIMIT, tooDeep.reason());
    assertEquals("Folders nest more than 128 deep under d/d/.", tooDeep.getMessage());
    while (!deep.equals(site)) {
      Path parent = deep.getParent();
      Files.delete(deep);
      deep = parent;
    }
    Path large = site.resolve("large");
    try (var file = new java.io.RandomAccessFile(large.toFile(), "rw")) {
      file.setLength(MutationReview.LIMITS.bytes() + 1);
    }
    assertEquals(
        MutationReview.Failure.LIMIT,
        assertThrows(
                MutationReview.ReviewException.class,
                () -> capture(site, exe, config, MutationReview.Mode.ROLLBACK))
            .reason());
    Files.delete(large);
    try (var file = new java.io.RandomAccessFile(exe.toFile(), "rw")) {
      file.setLength(64L * 1024 * 1024 + 1);
    }
    var engine =
        assertThrows(
            MutationReview.ReviewException.class,
            () -> capture(site, exe, config, MutationReview.Mode.ROLLBACK));
    assertEquals(MutationReview.Failure.LIMIT, engine.reason());
    assertEquals("The engine file is larger than 64 MB: " + exe, engine.getMessage());
  }

  private static final String PLAN = "p-49bcd844612d72ac";

  /// The one-box plan in a site, with the engine and a sandbox servers file beside it.
  private Path[] applySite() throws Exception {
    Path site = Files.createDirectory(temp.resolve("site"));
    copyTree(
        Path.of("src/test/resources/contracts/plan-directory/one-box/.ae"), site.resolve(".ae"));
    Files.writeString(site.resolve("site.ae"), "site one_box {}\n");
    Path exe = temp.resolve("executable");
    Files.writeString(exe, "fake");
    assertTrue(exe.toFile().setExecutable(true));
    Path config = temp.resolve("config");
    Files.writeString(
        config,
        "{\"sandbox\":{\"key\":\"secretToken\",\"port\":1,\"sandbox\":true,\"sites\":[\"/site\"]}}");
    return new Path[] {site, exe, config};
  }

  private static MutationReview apply(Path[] fixture) throws Exception {
    return MutationReview.capture(
        MutationReview.Mode.APPLY, new Engine(fixture[1]), fixture[0], fixture[2], "sandbox", PLAN);
  }

  private static void write(Path file, String text) throws Exception {
    Files.createDirectories(file.getParent());
    Files.writeString(file, text);
  }

  private static void sparse(Path file, long length) throws Exception {
    Files.createDirectories(file.getParent());
    try (var out = new java.io.RandomAccessFile(file.toFile(), "rw")) {
      out.setLength(length);
    }
  }

  @Test
  void saysWhenARollbackWouldBePastWhatAReviewChecks() throws Exception {
    var fixture = applySite();
    Path site = fixture[0];
    int entries = 0;
    long checked = 0;
    try (var walk = Files.walk(site)) {
      for (Path path : walk.filter(path -> !path.equals(site)).toList()) {
        boolean unread = false;
        for (Path part = site.relativize(path); part != null; part = part.getParent())
          unread |= new MutationReview.Inputs(PLAN, false).unread(part.toString());
        if (unread) continue;
        entries++;
        if (Files.isRegularFile(path)) checked += Files.size(path);
      }
    }
    long plan = 0;
    try (var walk = Files.walk(site.resolve(".ae/plans/" + PLAN))) {
      for (Path path : walk.filter(Files::isRegularFile).toList()) plan += Files.size(path);
    }
    assertTrue(plan > 0);
    // The record adds a folder of three files, and its bytes and the index's are about the plan's.
    assertFalse(beyond(fixture, entries + 4, checked + plan));
    assertTrue(beyond(fixture, entries + 3, checked + plan));
    assertTrue(beyond(fixture, entries + 4, checked + plan - 1));
    assertFalse(apply(fixture).rollbackBeyondLimits());
  }

  private static boolean beyond(Path[] fixture, int entries, long bytes) throws Exception {
    return beyond(fixture, PLAN, new MutationReview.Limits(entries, 128, bytes));
  }

  private static boolean beyond(Path[] fixture, String plan, MutationReview.Limits limits)
      throws Exception {
    return MutationReview.capture(
            MutationReview.Mode.APPLY,
            fixture[1],
            fixture[0],
            fixture[2],
            "sandbox",
            plan,
            new Engine(fixture[1]),
            limits)
        .rollbackBeyondLimits();
  }

  @Test
  void countsTheOwnershipIndexTowardWhatAnApplyAddsToIt() throws Exception {
    var fixture = applySite();
    Path site = fixture[0];
    copyTree(Path.of("src/test/resources/ownership-index/merged-claim"), site);
    long index = bytes(site.resolve("index"));
    long plan = bytes(site.resolve(".ae/plans/" + PLAN));
    assertTrue(index > 0);
    var limits = MutationReview.LIMITS;

    assertFalse(beyond(fixture, PLAN, limits.indexing(index + plan)));
    assertTrue(beyond(fixture, PLAN, limits.indexing(index + plan - 1)));
  }

  private static long bytes(Path folder) throws Exception {
    long bytes = 0;
    try (var walk = Files.walk(folder)) {
      for (Path path : walk.filter(Files::isRegularFile).toList()) bytes += Files.size(path);
    }
    return bytes;
  }

  @Test
  void refusesAnApplyTheServerWouldRefuseForItsSize() throws Exception {
    var fixture = applySite();
    Path site = fixture[0];
    copyTree(
        Path.of("src/test/resources/contracts/plan-directory/staged/.ae/plans"),
        site.resolve(".ae/plans"));
    var entries = MutationReview.LIMITS.entries();
    var records = MutationReview.LIMITS.records();
    long bytes = MutationReview.LIMITS.bytes();

    var small = new MutationReview.Limits(entries, 128, bytes, records, 100, 2_000_000);
    var one =
        assertThrows(MutationReview.ReviewException.class, () -> beyond(fixture, PLAN, small));
    assertEquals(MutationReview.Failure.TOO_LARGE_FOR_SERVER, one.reason());
    assertTrue(one.getMessage().contains("this plan is larger"), one.getMessage());
    assertTrue(one.getMessage().contains("Plan it again with --stage,"), one.getMessage());

    var few = new MutationReview.Limits(entries, 128, bytes, records, 64L << 20, 60);
    var stage =
        assertThrows(
            MutationReview.ReviewException.class, () -> beyond(fixture, "p-e97e74ba688be2ce", few));
    assertEquals(
        "The server would refuse this Apply: it takes at most 60 cells in one request, and stage 1"
            + " of this plan writes or clears more. Plan it again with a smaller --stage, then"
            + " review the new plan.",
        stage.getMessage());
  }

  @Test
  void countsARecordForEachStageOfAStagedApply() throws Exception {
    var fixture = applySite();
    Path site = fixture[0];
    copyTree(
        Path.of("src/test/resources/contracts/plan-directory/staged/.ae/plans"),
        site.resolve(".ae/plans"));
    String plan = "p-e97e74ba688be2ce";
    long bytes = MutationReview.LIMITS.bytes();
    int entries = MutationReview.LIMITS.entries();

    // Three stages, so three records on a site with none.
    assertTrue(beyond(fixture, plan, new MutationReview.Limits(entries, 128, bytes, 2)));
    assertFalse(beyond(fixture, plan, new MutationReview.Limits(entries, 128, bytes, 3)));
    int checked = 1;
    while (!reviews(fixture, plan, new MutationReview.Limits(checked, 128, bytes))) checked++;
    int fewest = checked;
    while (beyond(fixture, plan, new MutationReview.Limits(fewest, 128, bytes))) fewest++;
    // Each of the three is a folder of three files.
    assertEquals(checked + 12, fewest);
  }

  private static boolean reviews(Path[] fixture, String plan, MutationReview.Limits limits)
      throws Exception {
    try {
      beyond(fixture, plan, limits);
      return true;
    } catch (MutationReview.ReviewException past) {
      return false;
    }
  }

  @Test
  void reviewsASiteWhoseCachesAndStoresAreLarge() throws Exception {
    var fixture = applySite();
    Path site = fixture[0], ae = site.resolve(".ae");
    // More tiles than the review once allowed in the whole site, and a store file larger than the
    // review may read.
    Path snapshots = ae.resolve("snapshots");
    for (int i = 0; i <= 10_000; i++)
      Files.createFile(snapshots.resolve(String.format("%064x.json", i)));
    sparse(ae.resolve("manifests/" + "a".repeat(64) + ".json"), MutationReview.LIMITS.bytes() + 1);
    for (var store :
        java.util.List.of(
            "scene/tiles/t.0.0.json",
            "studio/annotations.json",
            "jobs/j-1/events.jsonl",
            "registry/" + "b".repeat(64) + ".json",
            "components/" + "c".repeat(64) + ".jar",
            "libraries/" + "d".repeat(64) + "/lib.ae",
            "fetches/" + "e".repeat(64) + ".json",
            "plans/p-0000000000000000/manifest.json",
            "plans/" + PLAN + "/renders/renders.json")) write(ae.resolve(store), "before");
    write(site.resolve(".git/objects/aa/bb"), "before");
    var review = apply(fixture);
    // A store, cache or other plan changing after the review leaves it standing.
    Files.writeString(ae.resolve("scene/tiles/t.0.0.json"), "after");
    Files.createFile(snapshots.resolve("f".repeat(64) + ".json"));
    write(ae.resolve("jobs/j-2/events.jsonl"), "after");
    write(ae.resolve("plans/p-1111111111111111/manifest.json"), "after");
    Files.writeString(ae.resolve("plans/" + PLAN + "/renders/renders.json"), "after");
    Files.writeString(ae.resolve("fetches/" + "e".repeat(64) + ".json"), "after");
    write(site.resolve(".git/objects/cc/dd"), "after");
    review.checkInputs();
    review.revalidate();
  }

  @Test
  void aChangeToAFileTheCommandReadsEndsTheReview() throws Exception {
    var fixture = applySite();
    Path site = fixture[0], ae = site.resolve(".ae");
    write(site.resolve("ae.lock"), "before");
    write(ae.resolve("reviews/" + PLAN + ".json"), "before");
    write(site.resolve("data/stores/solver/state.json"), "before");
    for (var file :
        java.util.List.of(
            ae.resolve("plans/" + PLAN + "/manifest.json"),
            ae.resolve("plans/" + PLAN + "/order.json"),
            ae.resolve("protections.json"),
            ae.resolve("reviews/" + PLAN + ".json"),
            site.resolve("ae.lock"),
            site.resolve("site.ae"),
            site.resolve("data/stores/solver/state.json"))) {
      var review = apply(fixture);
      byte[] before = Files.readAllBytes(file);
      Files.writeString(file, "changed", java.nio.file.StandardOpenOption.APPEND);
      assertEquals(
          MutationReview.Failure.CHANGED,
          assertThrows(MutationReview.ReviewException.class, review::revalidate).reason(),
          file.toString());
      Files.write(file, before);
    }
    var review = apply(fixture);
    write(ae.resolve("index/pending.json"), "{}");
    assertEquals(
        MutationReview.Failure.CHANGED,
        assertThrows(MutationReview.ReviewException.class, review::checkInputs).reason());
  }

  @Test
  void aChangeToTheReceiptsOrIndexEndsARollbackReview() throws Exception {
    Path site = Files.createDirectory(temp.resolve("site"));
    copyTree(Path.of("src/test/resources/ownership-index/merged-claim"), site);
    write(site.resolve(".ae/snapshots/" + "a".repeat(64) + ".json"), "tile");
    Path exe = temp.resolve("executable");
    Files.writeString(exe, "fake");
    assertTrue(exe.toFile().setExecutable(true));
    Path config = temp.resolve("config");
    Files.writeString(
        config,
        "{\"sandbox\":{\"key\":\"secretToken\",\"port\":1,\"sandbox\":true,\"sites\":[\"/site\"]}}");
    Path receipt = site.resolve("receipts").resolve(RECEIPT).resolve("receipt.json");
    Path index = site.resolve("index/manifest.json");
    for (Path file : java.util.List.of(receipt, index)) {
      var review = capture(site, exe, config, MutationReview.Mode.ROLLBACK);
      Files.writeString(site.resolve(".ae/snapshots/" + "a".repeat(64) + ".json"), "other tile");
      review.checkInputs();
      byte[] before = Files.readAllBytes(file);
      Files.writeString(file, " ", java.nio.file.StandardOpenOption.APPEND);
      assertEquals(
          MutationReview.Failure.CHANGED,
          assertThrows(MutationReview.ReviewException.class, review::revalidate).reason(),
          file.toString());
      Files.write(file, before);
    }
  }

  @Test
  void theDepthMessageNamesTheTopFoldersWhateverTheLimit() throws Exception {
    var fixture = applySite();
    Files.createDirectories(fixture[0].resolve("data/a/b"));
    for (var limit : java.util.List.of(0, 1, 2)) {
      var shallow = new MutationReview.Limits(MutationReview.LIMITS.entries(), limit, 1L << 30);
      var failure =
          assertThrows(
              MutationReview.ReviewException.class,
              () ->
                  MutationReview.capture(
                      MutationReview.Mode.APPLY,
                      fixture[1],
                      fixture[0],
                      fixture[2],
                      "sandbox",
                      PLAN,
                      new Engine(fixture[1]),
                      shallow));
      assertEquals(MutationReview.Failure.LIMIT, failure.reason());
      assertTrue(
          failure.getMessage().startsWith("Folders nest more than " + limit + " deep under "),
          failure.getMessage());
      // The one-box plan nests 3 deep in .ae and data/a/b 3 deep, so the top two names show.
      assertTrue(
          failure
              .getMessage()
              .matches("[^\\n]* under (\\.ae|data)/" + (limit == 0 ? "" : "[^/]+/") + "\\."),
          failure.getMessage());
    }
  }

  /// On macOS a backslash is an ordinary character in a name, so a top-level file named like a
  /// cache folder is a site file like any other.
  @Test
  void aNameWithABackslashIsNotTakenForAFolder() throws Exception {
    var fixture = applySite();
    Path lookalike = fixture[0].resolve(".ae\\scene");
    Files.writeString(lookalike, "before");
    var review = apply(fixture);
    Files.writeString(lookalike, "after");
    assertEquals(
        MutationReview.Failure.CHANGED,
        assertThrows(MutationReview.ReviewException.class, review::revalidate).reason());
  }

  @Test
  void leavesOutOnlyWhatTheCommandCannotRead() {
    for (var name :
        java.util.List.of(
            ".ae/jobs",
            ".ae/scene",
            ".ae/studio",
            ".ae/snapshots",
            ".ae/manifests",
            ".ae/registry",
            ".ae/components",
            ".ae/libraries",
            ".ae/fetches",
            ".ae/plans/p-0000000000000000",
            ".ae/plans/publish0.tmp",
            ".ae/plans/" + PLAN + "/renders",
            ".git",
            // Where the agent's runtime keeps files while a turn runs. No engine command reads it.
            ".claude")) assertTrue(new MutationReview.Inputs(PLAN, false).unread(name), name);
    for (var name :
        java.util.List.of(
            ".ae",
            ".ae/plans",
            ".ae/plans/" + PLAN,
            ".ae/plans/" + PLAN + "/manifest.json",
            ".ae/plans/" + PLAN + "/cells",
            ".ae/protections.json",
            ".ae/index",
            ".ae/reviews",
            ".ae/fidelity",
            ".ae/stores",
            "receipts",
            "index",
            "data",
            "site.ae",
            "ae.lock",
            "data/.git",
            "snapshots")) assertFalse(new MutationReview.Inputs(PLAN, false).unread(name), name);
    // A rollback reads no plan file but its renders, which the live gate checks against the
    // inspection record the review keeps.
    assertTrue(new MutationReview.Inputs(null, false).unread(".ae/plans/" + PLAN));
  }

  @Test
  void aSiteBeyondTheLimitsSaysWhichLimitAndWhere() throws Exception {
    var fixture = applySite();
    Path site = fixture[0];
    // The one-box site has 12 entries to check here; a small limit stands in for 50,000.
    var few = new MutationReview.Limits(20, 128, MutationReview.LIMITS.bytes());
    Path data = Files.createDirectories(site.resolve("data/many"));
    for (int i = 0; i < 20; i++) Files.createFile(data.resolve("f" + i));
    var entries =
        assertThrows(
            MutationReview.ReviewException.class,
            () ->
                MutationReview.capture(
                    MutationReview.Mode.APPLY,
                    fixture[1],
                    site,
                    fixture[2],
                    "sandbox",
                    PLAN,
                    new Engine(fixture[1]),
                    few));
    assertEquals(MutationReview.Failure.LIMIT, entries.reason());
    assertEquals(
        "The site has more than 20 files and folders to check. Studio stopped counting in"
            + " data/many/.",
        entries.getMessage());
    // Under the limit, a review made with it checks the same limit again before the run.
    for (int i = 0; i < 15; i++) Files.delete(data.resolve("f" + i));
    var review =
        MutationReview.capture(
            MutationReview.Mode.APPLY,
            fixture[1],
            site,
            fixture[2],
            "sandbox",
            PLAN,
            new Engine(fixture[1]),
            few);
    for (int i = 0; i < 5; i++) Files.createFile(data.resolve("f" + i));
    assertEquals(
        MutationReview.Failure.LIMIT,
        assertThrows(MutationReview.ReviewException.class, review::checkInputs).reason());
    try (var files = Files.list(data)) {
      for (Path file : files.toList()) Files.delete(file);
    }
    sparse(site.resolve("data/huge.bin"), MutationReview.LIMITS.bytes() + 1);
    var bytes = assertThrows(MutationReview.ReviewException.class, () -> apply(fixture));
    assertEquals(MutationReview.Failure.LIMIT, bytes.reason());
    assertEquals(
        "The files to check hold more than 16 GB. Studio stopped at data/huge.bin.",
        bytes.getMessage());
  }
}
