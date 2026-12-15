package org.assemblyengine.studio.demo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReviewEngineRepliesTest {
  private static final String DESIGN_CELLS = "ae/scene/designCells";

  @TempDir Path site;

  @Test
  void aRequestKeepsItsHoldWhenTheNextIsArmedDuringDispatch() {
    var replies = new ReviewEngineReplies();
    var firstReply = new CompletableFuture<Object>();
    var secondReply = new CompletableFuture<Object>();
    var otherReply = CompletableFuture.<Object>completedFuture("other cells");
    var nextHold = new CompletableFuture<ReviewEngineReplies.Held>();
    var engine =
        cellsServer(compile -> {
          return switch (compile) {
            case "first" -> {
              // Arm the second hold before the delegated request for the first returns.
              nextHold.complete(replies.hold("second"));
              yield firstReply;
            }
            case "second" -> secondReply;
            default -> otherReply;
          };
        });
    var server = replies.site(site, engine).lsp();

    try (var first = replies.hold("first")) {
      assertSame(otherReply, server.request(DESIGN_CELLS, Map.of("compile", "other"), 0));
      var firstDelivery = server.request(DESIGN_CELLS, Map.of("compile", "first"), 0);
      var second = nextHold.getNow(null);
      assertNotNull(second);
      try (second) {
        var secondDelivery = server.request(DESIGN_CELLS, Map.of("compile", "second"), 0);
        firstReply.complete("first cells");
        assertTrue(first.answered().isDone());
        assertFalse(firstDelivery.isDone());
        assertFalse(second.answered().isDone());
        first.deliver();
        assertEquals("first cells", firstDelivery.getNow(null));

        second.deliver();
        assertFalse(secondDelivery.isDone());
        secondReply.complete("second cells");
        assertTrue(second.answered().isDone());
        assertEquals("second cells", secondDelivery.getNow(null));
      }
    }
  }

  private static LanguageServer cellsServer(Function<String, CompletableFuture<Object>> request) {
    return (LanguageServer)
        Proxy.newProxyInstance(
            LanguageServer.class.getClassLoader(),
            new Class<?>[] {LanguageServer.class},
            (instance, method, args) -> {
              if (method.getName().equals("request")
                  && DESIGN_CELLS.equals(args[0])
                  && args[1] instanceof Map<?, ?> params
                  && params.get("compile") instanceof String compile) {
                return request.apply(compile);
              }
              throw new AssertionError("Unexpected engine call " + method);
            });
  }
}
