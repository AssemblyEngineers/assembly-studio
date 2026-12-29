package org.assemblyengine.studio.workspace.inspector;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.serve.WorkspaceClient.PrintResult;

/// The print of one Inspector edit, which waits for a design check instead of being refused for it.
///
/// An edit is held when the design is being checked, or has changed since the form that made it was
/// filled. A held edit is printed from the design as it is after the check, and only if what the
/// person saw there still stands, so it neither overwrites text they didn't see nor needs a second
/// press.
final class WaitingPrint
    implements Supplier<CompletableFuture<PrintResult>>, InspectorEdits.Waiting {
  /// Why a held edit can't be made after all, in the words the person reads.
  static final class Refused extends RuntimeException {
    private Refused(String message) {
      super(message);
    }
  }

  private final LanguageServer lsp;
  private final String label;
  private final Object input;
  private final EditSource seen;
  private final Supplier<CompletableFuture<PrintResult>> asMade;
  private final Function<EditSource, CompletableFuture<PrintResult>> reprint;
  private EditSource basis;
  private boolean held;

  /// @param input which setting the edit sets, so a newer edit of it can replace this one
  /// @param seen the reading that filled the form
  /// @param asMade prints from that reading
  /// @param reprint prints from a later one, or refuses if the setting changed
  WaitingPrint(
      LanguageServer lsp,
      String label,
      Object input,
      EditSource seen,
      Supplier<CompletableFuture<PrintResult>> asMade,
      Function<EditSource, CompletableFuture<PrintResult>> reprint) {
    this.lsp = lsp;
    this.label = label;
    this.input = input;
    this.seen = seen;
    this.asMade = asMade;
    this.reprint = reprint;
    basis = seen;
  }

  static CompletableFuture<PrintResult> refused(String message) {
    return CompletableFuture.failedFuture(new Refused(message));
  }

  @Override
  public Object input() {
    return input;
  }

  @Override
  public boolean held() {
    held |= lsp.checkingDesign() || !seen.current(lsp);
    return held;
  }

  @Override
  public void hold() {
    held = true;
  }

  @Override
  public boolean fresh() {
    return basis.current(lsp) && !lsp.checkingDesign();
  }

  @Override
  public CompletableFuture<PrintResult> get() {
    if (!held()) return asMade.get();
    var settled = settled();
    var sent = new AtomicReference<CompletableFuture<PrintResult>>();
    var reply =
        settled.thenCompose(ignored -> {
          sent.set(print());
          return sent.get();
        });
    reply.whenComplete((result, failure) -> {
      settled.cancel(false);
      if (reply.isCancelled() && sent.get() != null) sent.get().cancel(false);
    });
    return reply;
  }

  /// Completes on the event thread once no design check is running on the edit's connection.
  private CompletableFuture<Void> settled() {
    var settled = new CompletableFuture<Void>();
    Runnable look =
        () -> {
          if (!checking()) settled.complete(null);
        };
    var unsubscribe = lsp.onChange(() -> SwingUtilities.invokeLater(look));
    settled.whenComplete((ignored, failure) -> unsubscribe.run());
    look.run();
    return settled;
  }

  private boolean checking() {
    return lsp.connectionGeneration() == seen.connection()
        && (lsp.checkingDesign() || lsp.state() == LanguageServer.State.RELOADING);
  }

  private CompletableFuture<PrintResult> print() {
    var state = lsp.state();
    if (state == LanguageServer.State.STOPPED || state == LanguageServer.State.UNAVAILABLE)
      return refused(label + " wasn’t updated because the engine stopped.");
    if (lsp.connectionGeneration() != seen.connection())
      return refused(label + " wasn’t updated because the engine restarted.");
    if (basis.current(lsp)) return basis == seen ? asMade.get() : reprint.apply(basis);
    if (!lsp.designCurrent())
      return refused(label + " wasn’t updated because Studio couldn’t check the design.");
    basis =
        new EditSource(
            seen.selection(), seen.connection(), lsp.elementsSnapshot(), lsp.fileVersions());
    return reprint.apply(basis);
  }
}
