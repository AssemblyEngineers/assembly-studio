package org.assemblyengine.studio.diagnostics;

import java.util.function.LongConsumer;

public final class EdtBenchmark {
  private EdtBenchmark() {}

  public static void observe(LongConsumer sample) {
    StudioDiagnostics.edtLatency().measure(sample);
  }
}
