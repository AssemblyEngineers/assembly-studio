package org.assemblyengine.studio.queue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.platform.launcher.core.LauncherFactory;

class TestQueueTest {
  private static boolean stopSample;

  /// Passes in an ordinary run, and skips both its tests when the test below runs it.
  static class Sample {
    @BeforeAll
    static void begin() {
      assumeFalse(stopSample, "not here");
    }

    @Test
    void one() {}

    @Test
    void two() {}
  }

  static class Empty {}

  private static String result(Class<?> type, Path folder) throws Exception {
    TestQueue.run(LauncherFactory.create(), type.getName(), folder);
    return Files.readString(folder.resolve("TEST-" + type.getName() + ".xml"));
  }

  private static String counts(String xml) {
    return xml.replaceAll("(?s).*(tests=.*?) errors=.*", "$1");
  }

  @Test
  void aClassStoppedByAnAssumptionCountsEachOfItsTestsAsSkipped(@TempDir Path folder)
      throws Exception {
    stopSample = true;
    try {
      assertEquals(
          "tests=\"2\" skipped=\"2\" failures=\"0\"", counts(result(Sample.class, folder)));
    } finally {
      stopSample = false;
    }
  }

  // A test that needs a window is named this way, and runs without one unless the queue leaves it
  // out.
  @Test
  void aPatternEndingInAStarLeavesOutEveryNameThatGoesOnFromThere(@TempDir Path folder)
      throws Exception {
    var before = System.getProperty("studio.queue.without");
    System.setProperty("studio.queue.without", "*TestQueueTest$Sample.tw*");
    try {
      assertEquals(
          "tests=\"1\" skipped=\"0\" failures=\"0\"", counts(result(Sample.class, folder)));
    } finally {
      if (before == null) System.clearProperty("studio.queue.without");
      else System.setProperty("studio.queue.without", before);
    }
  }

  // The task takes a class without a result for one whose process ended before it did.
  @Test
  void aClassWithoutTestsStillLeavesAResult(@TempDir Path folder) throws Exception {
    assertEquals("tests=\"0\" skipped=\"0\" failures=\"0\"", counts(result(Empty.class, folder)));
  }
}
