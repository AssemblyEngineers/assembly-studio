package org.assemblyengine.studio.workspace.extension;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.ServeRefusal;
import org.assemblyengine.studio.serve.JobClient.Solver;
import org.junit.jupiter.api.Test;

class WorkspaceSolverCatalogTest {
  private static final List<Solver> SOLVERS =
      List.of(new Solver("earthworks", "grade", List.of("earthwork")));
  private static final Map<String, Object> SOLVER_REPLY =
      Map.of(
          "jobs",
          List.of(
              Map.of("component", "earthworks", "name", "grade", "kinds", List.of("earthwork"))));

  @Test
  void waitsForABindingAndRetriesARefusalAfterAnotherCheck() throws Exception {
    var engine = new Engine();
    var catalog = new WorkspaceSolverCatalog(engine.language(), () -> {});
    SwingUtilities.invokeAndWait(() -> {
      catalog.refresh();
      assertEquals(0, engine.requests.size());
      engine.bound = true;
      engine.checking = true;
      catalog.refresh();
      assertEquals(0, engine.requests.size());
      engine.checking = false;
      catalog.refresh();
      assertEquals(1, engine.requests.size());
      engine
          .requests
          .getFirst()
          .completeExceptionally(new ServeRefusal(-32801, "Content modified", Map.of()));
    });
    SwingUtilities.invokeAndWait(() -> {
      assertFalse(catalog.failed());
      catalog.refresh();
      assertEquals(1, engine.requests.size());
      engine.revision++;
      catalog.refresh();
      assertEquals(2, engine.requests.size());
      engine.requests.getLast().complete(SOLVER_REPLY);
    });
    SwingUtilities.invokeAndWait(() -> assertEquals(SOLVERS, catalog.current()));
  }

  @Test
  void keepsOnlyLayoutEvidenceAcrossConnectionsAndDropsLateReplies() throws Exception {
    var engine = new Engine();
    var catalog = new WorkspaceSolverCatalog(engine.language(), () -> {});
    SwingUtilities.invokeAndWait(() -> {
      engine.bound = true;
      catalog.refresh();
      engine.requests.getLast().complete(SOLVER_REPLY);
    });
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(SOLVERS, catalog.current());
      engine.connection++;
      engine.state = LanguageServer.State.RELOADING;
      catalog.refresh();
      assertEquals(1, engine.requests.size());
      assertEquals(SOLVERS, catalog.lastKnown());
      assertNull(catalog.current());
      engine.state = LanguageServer.State.READY;
      catalog.refresh();
      engine.connection++;
      catalog.refresh();
      assertEquals(3, engine.requests.size());
      engine.requests.get(1).complete(Map.of("jobs", List.of()));
    });
    SwingUtilities.invokeAndWait(() -> {
      assertNull(catalog.current());
      assertEquals(SOLVERS, catalog.lastKnown());
      engine.requests.getLast().complete(Map.of("jobs", List.of()));
    });
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(List.of(), catalog.current());
      assertEquals(List.of(), catalog.lastKnown());
    });
  }

  @Test
  void asksAgainAfterACheckSoAnAddedUsesLineOffersItsSolver() throws Exception {
    assertFollowsUses(Map.of("jobs", List.of()), List.of(), SOLVER_REPLY, SOLVERS);
  }

  @Test
  void asksAgainAfterACheckSoARemovedUsesLineWithdrawsItsSolver() throws Exception {
    assertFollowsUses(SOLVER_REPLY, SOLVERS, Map.of("jobs", List.of()), List.of());
  }

  /// The site's `uses` changes on a connection that stays open.
  private static void assertFollowsUses(
      Map<String, Object> before,
      List<Solver> offered,
      Map<String, Object> after,
      List<Solver> expected)
      throws Exception {
    var engine = new Engine();
    var catalog = new WorkspaceSolverCatalog(engine.language(), () -> {});
    SwingUtilities.invokeAndWait(() -> {
      engine.bound = true;
      catalog.refresh();
      engine.requests.getLast().complete(before);
    });
    SwingUtilities.invokeAndWait(() -> {
      catalog.refresh();
      assertEquals(1, engine.requests.size(), "one check is asked about once");
      engine.revision++;
      catalog.refresh();
      assertEquals(2, engine.requests.size());
      assertEquals(offered, catalog.current(), "the last answer stands meanwhile");
      engine.requests.getLast().complete(after);
    });
    SwingUtilities.invokeAndWait(() -> assertEquals(expected, catalog.current()));
  }

  private static final class Engine {
    private final List<CompletableFuture<Object>> requests = new ArrayList<>();
    private LanguageServer.State state = LanguageServer.State.READY;
    private long revision = 1;
    private long connection = 1;
    private boolean bound;
    private boolean checking;

    LanguageServer language() {
      return (LanguageServer)
          Proxy.newProxyInstance(
              LanguageServer.class.getClassLoader(),
              new Class<?>[] {LanguageServer.class},
              (proxy, method, args) ->
                  switch (method.getName()) {
                    case "state" -> state;
                    case "connectionGeneration" -> connection;
                    case "elementsRevision" -> revision;
                    case "checkingDesign" -> checking;
                    case "elementsSnapshot" -> bound ? Optional.of("retained") : Optional.empty();
                    case "request" -> request((String) args[0], (long) args[2]);
                    default -> throw new AssertionError(method);
                  });
    }

    private CompletableFuture<Object> request(String method, long expectedConnection) {
      assertEquals("ae/job/list", method);
      assertEquals(connection, expectedConnection);
      var reply = new CompletableFuture<Object>();
      requests.add(reply);
      return reply;
    }
  }
}
