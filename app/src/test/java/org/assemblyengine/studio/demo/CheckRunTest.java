package org.assemblyengine.studio.demo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class CheckRunTest {
  @Test
  void recordedCheckKeepsFindingsWhenTheProducerReusesItsBuffer() {
    var finding = new CheckRun.Finding("AE7001", "different", "Cells differ", null, null);
    var source = new ArrayList<>(List.of(finding));
    var check = new CheckRun("r-000000000001", "p-0123456789abcdef", "different", 1, source);
    source.clear();
    assertEquals(List.of(finding), check.findings());
    assertThrows(UnsupportedOperationException.class, () -> check.findings().clear());
  }
}
