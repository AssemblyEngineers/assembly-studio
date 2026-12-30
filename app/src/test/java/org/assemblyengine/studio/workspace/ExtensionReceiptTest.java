package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.swing.JLabel;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.api.SiteFiles;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.extension.ExtensionReceipts;
import org.assemblyengine.studio.workspace.plan.PlanPane;
import org.assemblyengine.studio.workspace.plan.PlanTestHooks;
import org.assemblyengine.studio.workspace.plan.ReceiptSummary;
import org.assemblyengine.studio.workspace.plan.SavedArtifactCatalog;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ExtensionReceiptTest {
  private static final String RECEIPT = "r-000000000001";
  private static final Path CONTRACTS = Path.of("src/test/resources/contracts");
  private static final Path MUTATION = Path.of("src/test/resources/mutation-evidence");
  @TempDir Path temp;

  @Test
  void worldLookupUsesTheAssemblyHistoryInsteadOfLegacyReceipts() throws Exception {
    var root = temp.toRealPath();
    Files.createDirectories(root.resolve(".ae-world/history/entries"));
    Files.writeString(
        root.resolve(".ae-world/format.json"), "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
    Files.writeString(root.resolve("world.ae"), "world hall { format = 2 language = 1 }");
    Files.createDirectory(root.resolve("bay"));
    Files.writeString(
        root.resolve("bay/assembly.ae"),
        "assembly bay { dimension = \"minecraft:overworld\" bounds = { min = [0,0,0] max = [1,2,3] } }");
    var world =
        new WorldInspection.World(
            WorldFormat.read(root, "hall", "bay"),
            new WorldInspection.Assembly(
                "bay",
                "minecraft:overworld",
                new WorldInspection.Point(0, 0, 0),
                new WorldInspection.Point(1, 2, 3)),
            null);
    var receipts =
        new ExtensionReceipts(
            new SiteScope(root, world),
            WorkspaceEngine.none(),
            null,
            null,
            new SavedArtifactCatalog(),
            ignored -> {});
    assertInstanceOf(SiteFiles.NotApplied.class, receipts.applied(root, "gate"));
    assertInstanceOf(SiteFiles.Unknown.class, receipts.applied(root, "other.gate"));
    assertInstanceOf(SiteFiles.Unknown.class, receipts.applied(root.resolve("bay"), "gate"));
    Files.writeString(root.resolve(".ae-world/history/entries/" + RECEIPT), "invalid");
    assertInstanceOf(SiteFiles.Unknown.class, receipts.applied(root, "gate"));
  }

  @Test
  void reportsAnAppliedElementAndOpensTheExistingReceiptView() throws Exception {
    var open = ExtensionUiFixture.open(temp.toRealPath(), Theme.DARK);
    var view = open.view();
    try {
      var root = open.site().root();
      copy(
          MUTATION.resolve("plan-directory/staged-door-and-floor/.ae/plans"),
          root.resolve(".ae/plans"));
      copy(MUTATION.resolve("receipt/applied-staged/receipts"), root.resolve("receipts"));
      copy(MUTATION.resolve("index/merged-staged/index"), root.resolve("index"));
      String latest = "r-000000000002";
      var context = edt(() -> view.extensionSession().loadedModules().getFirst().context());
      var files = edt(context::siteFiles);
      var background = edt(context::background);
      var lookup = new CompletableFuture<SiteFiles.AppliedReceipt>();
      edt(() ->
          background.submit(
              () -> files.appliedReceipt("doorway"),
              lookup::complete,
              lookup::completeExceptionally));
      var applied = assertInstanceOf(SiteFiles.Applied.class, lookup.get(5, TimeUnit.SECONDS));
      assertEquals(latest, applied.receiptId());
      assertTrue(applied.rollbackCommand().isEmpty(), "No servers file is configured");
      assertThrows(IllegalStateException.class, () -> files.openReceipt(latest));
      edt(() -> {
        assertThrows(IllegalStateException.class, () -> files.appliedReceipt("doorway"));
        assertFalse(
            PlanTestHooks.isReceiptShowing(WorkspaceTestSupport.component(view, PlanPane.class)));
        assertFalse(files.openReceipt("r-000000000042"));
        assertTrue(files.openReceipt(applied.receiptId()));
        assertTrue(
            PlanTestHooks.isReceiptShowing(WorkspaceTestSupport.component(view, PlanPane.class)));
        var receipt = WorkspaceTestSupport.component(view, ReceiptSummary.class);
        var id = (JLabel) ExtensionUiFixture.named(receipt, "receiptId");
        assertEquals(latest, id.getToolTipText());
        return null;
      });

      var engineFile =
          Files.writeString(temp.toRealPath().resolve("ae executable"), "#!/bin/sh\nexit 0\n");
      assertTrue(engineFile.toFile().setExecutable(true));
      var engine = Engine.of(engineFile);
      edt(() -> {
        view.engines().use(engine);
        return null;
      });
      assertTrue(
          assertInstanceOf(SiteFiles.Applied.class, files.appliedReceipt("doorway"))
              .rollbackCommand()
              .isEmpty(),
          "A configured engine alone must not produce a placeholder command");
      // The file is outside the site, where the site remembers it.
      var config =
          Files.createDirectory(temp.toRealPath().resolve("machine")).resolve("servers.json");
      edt(() -> {
        view.siteMemory().update(state -> state.withServers(config, "sandbox", null));
        return null;
      });
      Files.writeString(
          config,
          """
          {"sandbox":{"sites":[%s],"sandbox":true,"port":25580,
            "key":"c2FuZGJveC1rZXktZm9yLWZpeHR1cmVzLW9ubHk="}}
          """
              .formatted(Json.encode(root.toString())));
      var withCommand = assertInstanceOf(SiteFiles.Applied.class, files.appliedReceipt("doorway"));
      assertEquals(
          "'"
              + engine.executable()
              + "' --json rollback "
              + latest
              + " --servers "
              + config
              + " --server sandbox",
          withCommand.rollbackCommand().orElseThrow());
    } finally {
      edt(() -> {
        view.dispose();
        return null;
      });
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"rolled-back", "unrelated", "unreadable", "missing", "missing-plan"})
  void distinguishesNoApplicationFromUncertainRecords(String state) throws Exception {
    var open = ExtensionUiFixture.open(temp.toRealPath(), Theme.DARK);
    try {
      var root = open.site().root();
      var files =
          edt(() ->
              open.view().extensionSession().loadedModules().getFirst().context().siteFiles());
      if (!state.equals("missing")) {
        var fixture = state.equals("rolled-back") ? state : "applied";
        copy(CONTRACTS.resolve("receipt-store/" + fixture + "/receipts"), root.resolve("receipts"));
      }
      if (state.equals("unreadable")) {
        var receipt = root.resolve("receipts/" + RECEIPT + "/receipt.json");
        Files.delete(receipt);
        Files.createDirectory(receipt);
      }
      if (!state.equals("missing-plan"))
        copy(CONTRACTS.resolve("plan-directory/one-box/.ae/plans"), root.resolve(".ae/plans"));
      var result = files.appliedReceipt(state.equals("unrelated") ? "other_element" : "floor");
      if (state.equals("rolled-back") || state.equals("unrelated"))
        assertInstanceOf(SiteFiles.NotApplied.class, result);
      else assertInstanceOf(SiteFiles.Unknown.class, result);
    } finally {
      edt(() -> {
        open.view().dispose();
        return null;
      });
    }
  }

  private static void copy(Path source, Path target) throws Exception {
    try (var files = Files.walk(source)) {
      for (Path file : files.toList()) {
        var destination = target.resolve(source.relativize(file));
        if (Files.isDirectory(file)) Files.createDirectories(destination);
        else Files.copy(file, destination);
      }
    }
  }
}
