package org.assemblyengine.studio.workspace.drawing;

import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import org.assemblyengine.studio.serve.ServeChannel;
import org.junit.jupiter.api.Test;

class StartChannelTest {
  // A tool can start a solve, on the channel that guards its own starts.
  @Test
  void aSolveStartedFromAToolDatesTheDesignFiles() {
    var dated = new CompletableFuture<List<String>>();
    var delegate =
        new ServeChannel() {
          @Override
          public CompletableFuture<List<String>> dateDesigns() {
            return dated;
          }

          @Override
          public CompletableFuture<Object> request(String method, Map<String, Object> params) {
            throw new UnsupportedOperationException();
          }

          @Override
          public boolean notify(String method, Map<String, Object> params, Object coalesceKey) {
            throw new UnsupportedOperationException();
          }

          @Override
          public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
            throw new UnsupportedOperationException();
          }
        };

    assertSame(dated, new StartChannel(delegate, null).dateDesigns());
  }
}
