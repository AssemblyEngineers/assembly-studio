package org.assemblyengine.studio.testkit;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.assemblyengine.studio.api.StudioModule;

/// Lifecycle assertions run on Swing's event thread, before the host's safety-net cleanup.
public final class StudioModuleChecks {
  private StudioModuleChecks() {}

  public static void assertClosesCleanly(StudioModule module) {
    assertClosesCleanly(module, new FakeStudioContext());
  }

  /// Supply a configured context when the module needs recorded site files or workspace state.
  public static void assertClosesCleanly(StudioModule module, FakeStudioContext context) {
    Edt.call(() -> {
      try {
        try {
          module.start(context);
        } finally {
          module.close();
        }
        var outstanding = context.outstandingRegistrations();
        assertTrue(
            outstanding.isEmpty(), () -> "Module close leaked: " + String.join(", ", outstanding));
        module.close();
      } finally {
        context.close();
      }
      return null;
    });
  }
}
