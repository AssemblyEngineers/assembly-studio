package org.assemblyengine.studio.cli;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.OptionalInt;
import java.util.function.Consumer;

/** Observes complete reported stage lines only. The terminal outcome still uses the full stream. */
final class StageProgress implements Consumer<byte[]> {
  private final String plan, server;
  private final int total;
  private final ByteArrayOutputStream line = new ByteArrayOutputStream();
  private String start;
  private boolean ended;
  // Zero means no report yet. A resumed command can first report a later stage.
  private volatile int finished;

  StageProgress(String plan, String server, int total) {
    this.plan = plan;
    this.server = server;
    this.total = total;
  }

  int finished() {
    return finished;
  }

  public void accept(byte[] bytes) {
    for (byte b : bytes) {
      if (ended) return;
      if (b != '\n') {
        line.write(b);
        continue;
      }
      String text = line.toString(StandardCharsets.UTF_8);
      line.reset();
      if (start == null) {
        start = text + "\n";
        continue;
      }
      var evidence =
          MutationEvents.parse(
              start + text + "\n",
              OptionalInt.empty(),
              MutationReview.Mode.APPLY,
              plan,
              server,
              false);
      if (evidence.reportedStages().size() != 1) {
        ended = true;
        return;
      }
      long index = evidence.reportedStages().getFirst().stage();
      if (index < finished || index >= total) {
        ended = true;
        return;
      }
      finished = (int) StagePresentation.number(index);
    }
  }
}
