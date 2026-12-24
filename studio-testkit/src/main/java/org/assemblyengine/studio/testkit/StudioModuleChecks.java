package org.assemblyengine.studio.testkit;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.assemblyengine.studio.api.StudioModule;

/// Checks that a module releases its context registrations during shutdown on the Swing event
/// dispatch thread (EDT).
public final class StudioModuleChecks {
  private StudioModuleChecks() {}

  /// Runs [#assertClosesCleanly(StudioModule, FakeStudioContext)] with an empty dark context.
  ///
  /// @param module fresh module instance to start and close
  /// @throws AssertionError if the first shutdown leaves context registrations outstanding
  public static void assertClosesCleanly(StudioModule module) {
    assertClosesCleanly(module, new FakeStudioContext());
  }

  /// Starts the module on the EDT and calls its shutdown even if startup fails. After a successful
  /// start and shutdown, checks for live registrations before host cleanup. If none remain, calls
  /// module shutdown a second time to check that shutdown tolerates already released resources.
  /// Closes the supplied context in all cases, preserving the first failure and suppressing later
  /// cleanup failures. Resources created outside the context require their own assertions.
  ///
  /// @param module fresh module instance to start and close
  /// @param context open context with any site or workspace fixtures the module needs. Start with
  ///   no unrelated live registrations, since the assertion counts all of them
  /// @throws AssertionError if the first shutdown leaves context registrations outstanding
  public static void assertClosesCleanly(StudioModule module, FakeStudioContext context) {
    Edt.call(() -> {
      var cleanup = new Failures();
      cleanup.run(() -> {
        module.start(context);
        context.mounted();
      });
      cleanup.run(() -> module.close());
      if (!cleanup.failed()) {
        cleanup.run(() -> {
          var outstanding = context.outstandingRegistrations();
          assertTrue(
              outstanding.isEmpty(),
              () -> "Module close leaked: " + String.join(", ", outstanding));
          module.close();
        });
      }
      cleanup.run(() -> context.close());
      cleanup.finish();
      return null;
    });
  }
}
