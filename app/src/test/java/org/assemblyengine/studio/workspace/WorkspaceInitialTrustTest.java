package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Toolkit;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.settings.StudioPreferences.SiteTrust;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.engine.EngineTestHooks;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(20)
class WorkspaceInitialTrustTest {
  @TempDir Path temporary;
  private final TrustQuestion question = new TrustQuestion();
  private final CompletableFuture<Void> releaseCheckpointWorker = new CompletableFuture<>();
  private DemoSite site;
  private StudioPreferences preferences;
  private WorkspaceView view;

  @BeforeEach
  void prepare() throws Exception {
    site = DemoSite.openLocal(ExtensionUiFixture.copySite(temporary.resolve("site")));
    preferences = new StudioPreferences(temporary.resolve("state/preferences.properties"));
    ExtensionUiFixture.rememberConsent(site.root(), preferences.directory());
  }

  @AfterEach
  void close() throws Exception {
    try {
      if (view != null) SwingUtilities.invokeAndWait(view::dispose);
      if (question.opened.isDone()) question.answer(false);
      if (preferences != null) preferences.flushWrites().get(5, TimeUnit.SECONDS);
    } finally {
      releaseCheckpointWorker.complete(null);
    }
  }

  @Test
  void aRememberedExtensionWaitsThroughTheModalLoopAndCancelUntilExplicitTrust() throws Exception {
    open();
    question.opened.get(5, TimeUnit.SECONDS);
    var recovered = new CompletableFuture<Void>();
    var ready =
        edt(() -> {
          view.run("language.trust");
          assertEquals(1, question.asked);
          proposals(view.proposals()).afterWorkerForTest(() -> recovered.complete(null));
          return view.extensionSession().ready();
        });
    releaseCheckpointWorker.complete(null);
    recovered.get(5, TimeUnit.SECONDS);
    assertThrows(TimeoutException.class, () -> ready.get(1, TimeUnit.SECONDS));
    assertFalse(Files.exists(preferences.directory().resolve("cache/studio-modules")));

    question.answer(false);
    WorkspaceTestSupport.awaitLoaded(view);
    assertEquals(SiteTrust.DECLINED, preferences.siteTrust(site.root()));
    edt(() -> {
      assertFalse(ready.isDone());
      assertTrue(view.extensionSession().loadedModules().isEmpty());
      assertFalse(view.editorPanel().currentText().isBlank());
      assertNull(view.unavailableReason("language.trust"));
      assertEquals(1, question.asked);
      view.run("language.trust");
      return null;
    });

    ready.get(5, TimeUnit.SECONDS);
    assertEquals(SiteTrust.TRUSTED, preferences.siteTrust(site.root()));
    assertEquals(1, edt(() -> view.extensionSession().loadedModules().size()));
    assertEquals(LanguageServer.State.UNAVAILABLE, site.lsp().state());
  }

  @Test
  void acceptingTrustWaitsForCheckpointRecoveryAndKeepsTheFingerprintDecision() throws Exception {
    open();
    question.opened.get(5, TimeUnit.SECONDS);
    var session = edt(view::extensionSession);
    var fingerprint =
        edt(session::rememberedDecisions).get(5, TimeUnit.SECONDS).getFirst().fingerprint();
    session.disable(fingerprint).get(5, TimeUnit.SECONDS);

    question.answer(true);
    assertEquals(SiteTrust.TRUSTED, preferences.siteTrust(site.root()));
    // A session started too early would be ready by now.
    assertThrows(TimeoutException.class, () -> session.ready().get(1, TimeUnit.SECONDS));
    assertFalse(Files.exists(preferences.directory().resolve("cache/studio-modules")));

    releaseCheckpointWorker.complete(null);
    session.ready().get(5, TimeUnit.SECONDS);
    assertTrue(edt(session::loadedModules).isEmpty());
    assertFalse(edt(session::rememberedDecisions).get(5, TimeUnit.SECONDS).getFirst().allowed());
  }

  @Test
  void closingDuringTheTrustQuestionDiscardsItsLateAnswer() throws Exception {
    open();
    question.opened.get(5, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(view::dispose);
    question.answer(true);

    assertEquals(SiteTrust.UNASKED, preferences.siteTrust(site.root()));
    assertTrue(edt(() -> view.extensionSession().loadedModules().isEmpty()));
    assertFalse(Files.exists(preferences.directory().resolve("cache/studio-modules")));
    assertEquals(LanguageServer.State.UNAVAILABLE, site.lsp().state());
  }

  private void open() throws Exception {
    view =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          var runs = new MutationRuns();
          var opening =
              WorkspaceView.of(site)
                  .preferences(preferences)
                  .mutationRuns(runs)
                  .startups((path, session, stored, engines, parent, report) ->
                      EngineTestHooks.startup(
                          path,
                          session,
                          stored,
                          engines,
                          question,
                          Runnable::run,
                          SwingUtilities::invokeLater,
                          report))
                  .engine(WorkspaceEngine.none())
                  .build();
          proposals(opening.proposals()).holdWorkerForTest(releaseCheckpointWorker);
          return opening;
        });
  }

  /// Swing modality pumps the EDT while the call that asked the question is still on the stack.
  private static final class TrustQuestion implements EngineTestHooks.Prompt {
    private final CompletableFuture<Consumer<Boolean>> opened = new CompletableFuture<>();
    private final CompletableFuture<Void> returned = new CompletableFuture<>();
    private int asked;

    @Override
    public void ask(Path site, Consumer<Boolean> reply) {
      if (++asked > 1) {
        reply.accept(true);
        return;
      }
      var loop = Toolkit.getDefaultToolkit().getSystemEventQueue().createSecondaryLoop();
      var answer = new CompletableFuture<Boolean>();
      opened.complete(allowed -> {
        if (answer.complete(allowed)) loop.exit();
      });
      try {
        assertTrue(loop.enter());
        reply.accept(answer.join());
      } finally {
        returned.complete(null);
      }
    }

    void answer(boolean allowed) throws Exception {
      var dismiss = opened.get(5, TimeUnit.SECONDS);
      SwingUtilities.invokeAndWait(() -> dismiss.accept(allowed));
      returned.get(5, TimeUnit.SECONDS);
    }
  }
}
