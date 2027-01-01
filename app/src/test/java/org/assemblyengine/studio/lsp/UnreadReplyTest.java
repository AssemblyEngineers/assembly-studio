package org.assemblyengine.studio.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.function.Function;
import org.assemblyengine.studio.diagnostics.CapturedLog;
import org.junit.jupiter.api.Test;

/// What a call fails with when Studio meets an `Error` in reading its reply.
class UnreadReplyTest {
  @Test
  void runningOutOfMemoryIsSaidAndKeptInDiagnostics() throws Exception {
    var error = new OutOfMemoryError("Java heap space");
    var log = new CapturedLog();
    var failure = assertThrows(UnreadReply.class, () -> read(error));

    assertEquals("Studio ran out of memory reading the engine’s reply.", failure.getMessage());
    assertSame(error, failure.getCause());
    log.await("engine reply unread method=ae/test error=OutOfMemoryError");
  }

  @Test
  void anotherErrorSaysStudioCouldNotReadTheReply() {
    var failure = assertThrows(UnreadReply.class, () -> read(new StackOverflowError()));

    assertEquals("Studio couldn’t read the engine’s reply.", failure.getMessage());
  }

  private static void read(Error error) {
    Function<Object, Object> read =
        UnreadReply.reading(
            "ae/test",
            reply -> {
              throw error;
            });
    read.apply("reply");
  }
}
