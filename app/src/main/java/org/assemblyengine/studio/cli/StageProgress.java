package org.assemblyengine.studio.cli;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.OptionalInt;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

/** Observes complete reported stage lines only. The terminal outcome still uses the full stream. */
final class StageProgress implements Consumer<byte[]> {
  private final String plan, server, records;
  private final int total;
  private ByteArrayOutputStream line = new ByteArrayOutputStream();
  private @Nullable String start;
  private boolean ended;
  // Whether the next line is the one directly after the start, where a warning can be.
  private boolean afterStart = true;
  // Zero means no report yet. A resumed command can first report a later stage.
  private volatile int finished;

  StageProgress(String plan, String server, int total) {
    this(plan, server, total, "receipts");
  }

  StageProgress(String plan, String server, int total, String records) {
    this.records = records;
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
      // A run stays in the history, so the room a long line took is not held with it.
      line = new ByteArrayOutputStream();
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
              false,
              records);
      boolean warning = afterStart && !evidence.warnings().isEmpty();
      afterStart = false;
      if (warning) {
        // Later lines are read after the warning, as the stream has them.
        start += text + "\n";
        continue;
      }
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
