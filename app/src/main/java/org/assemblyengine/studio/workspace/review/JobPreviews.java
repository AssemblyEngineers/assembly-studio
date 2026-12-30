package org.assemblyengine.studio.workspace.review;

import java.awt.EventQueue;
import java.io.IOException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.extensions.ConfinedFiles;
import org.assemblyengine.studio.extensions.ExtensionCalls;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.proposal.Proposal;
import org.assemblyengine.studio.proposal.SolverOffer;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.jspecify.annotations.Nullable;

/// Only the bound job's proposed solution can be read, and only until the review ends.
public final class JobPreviews {
  private final SiteScope scope;

  /// @param binding the element a solve answers for, or null for a survey
  /// @param survey the survey's name, or null for a solve
  /// @param since the [System#nanoTime] from which a change of the design is later than the job
  record Origin(
      String component,
      long generation,
      Proposal.NamedSource source,
      JobClient.@Nullable Binding binding,
      @Nullable String survey,
      long since) {
    /// What a sentence about this job's result calls it.
    String kind() {
      return survey == null ? "solve" : "survey";
    }

    /// What to do about a result that can no longer be decided.
    String again() {
      return survey == null ? "Solve again." : "Run the survey again.";
    }
  }

  private record Receipt(long generation, Instant received) {}

  private final java.util.Map<String, Origin> origins =
      new java.util.concurrent.ConcurrentHashMap<>();
  private final java.util.Map<String, Receipt> receipts = new java.util.HashMap<>();

  public void started(String job, String component, long generation, JobClient.Binding binding) {
    started(job, component, generation, binding, System.nanoTime());
  }

  /// @param requestedAt the [System#nanoTime] before the engine was asked for the solve
  public void started(
      String job, String component, long generation, JobClient.Binding binding, long requestedAt) {
    var source = new Proposal.NamedSource("Solve " + binding.element(), name(component));
    bind(job, new Origin(component, generation, source, binding, null, requestedAt));
  }

  /// A survey's job, which answers for no element.
  public void surveyStarted(String job, String component, long generation, String survey) {
    var source = new Proposal.NamedSource("Survey " + name(survey), name(component));
    bind(job, new Origin(component, generation, source, null, survey, System.nanoTime()));
  }

  private void bind(String job, Origin origin) {
    decide(job, origins.get(job), "discarded");
    origins.put(job, origin);
  }

  @Nullable Origin origin(String job, long generation) {
    var origin = origins.get(job);
    return origin != null && origin.generation() == generation ? origin : null;
  }

  public static String name(String id) {
    var title = new StringBuilder();
    for (String word : id.split("[._-]+")) {
      if (word.isEmpty()) continue;
      if (!title.isEmpty()) title.append(' ');
      title.append(Character.toUpperCase(word.charAt(0))).append(word, 1, word.length());
    }
    return title.toString();
  }

  private @Nullable Data offered;
  private @Nullable Data reviewing;

  JobPreviews(Path site) {
    this(SiteScope.legacy(site.toAbsolutePath().normalize()));
  }

  JobPreviews(SiteScope scope) {
    this.scope = scope;
  }

  @Nullable Instant received(String job, long generation) {
    var receipt = receipts.get(job);
    return receipt != null && receipt.generation() == generation ? receipt.received() : null;
  }

  void received(String job, long generation, Instant at) {
    if (received(job, generation) == null) receipts.put(job, new Receipt(generation, at));
  }

  public @Nullable Data offer(String component, JobClient.Result result, long generation) {
    if (offered != null) offered.end("discarded");
    if (!result.job().matches("[0-9a-f]{64}")) return null;
    received(result.job(), generation, Instant.now());
    var origin = origin(result.job(), generation);
    if (origin == null || !origin.component().equals(component) || result.edit().isEmpty())
      return null;
    var changes = result.edit().get().changes();
    if (changes.isEmpty()
        || origin.survey() != null && (scope.world() != null) != result.surveyGuard().isPresent()
        || origin.survey() == null && !(changes.getFirst() instanceof WorkspaceEdit.SolvedFile))
      return null;
    offered = new Data(origin, result);
    return offered;
  }

  @Nullable Data reviewing(@Nullable Data expected, @Nullable WorkspaceEdit edit) {
    if (expected == null || offered != expected) return null;
    if (edit == null
        || edit.changes().isEmpty()
        || !expected.result.edit().orElseThrow().equals(edit)) {
      expected.end("discarded");
      return null;
    }
    if (reviewing != null) reviewing.end("discarded");
    // Ending the previous review can call extension code that replaces the offer.
    if (offered != expected) return null;
    reviewing = expected;
    offered = null;
    return reviewing;
  }

  @Nullable Data offered(String job, @Nullable Origin owner) {
    return offered != null && offered.origin == owner && offered.job.equals(job) ? offered : null;
  }

  /// The job whose result is still offered but not yet under review, read from the live offer: a
  /// result the module still holds, bound to this connection. Null when none waits.
  @Nullable String waiting(long generation) {
    if (offered == null || !offered.pending || offered.generation != generation) return null;
    return origins.get(offered.job) == offered.origin ? offered.job : null;
  }

  void decide(String job, @Nullable Origin owner, String decision) {
    if (owner == null || origins.get(job) != owner) return;
    origins.remove(job);
    receipts.remove(job);
    revokeData(job, owner, decision);
  }

  /// A failed guard closes access to the staged bytes. Keep the binding until Reject so Studio can
  /// discard this job without touching a newer run with the same id.
  void revokeData(String job, @Nullable Origin owner, String decision) {
    if (offered != null && offered.origin == owner && offered.job.equals(job))
      offered.end(decision);
    if (reviewing != null && reviewing.origin == owner && reviewing.job.equals(job))
      reviewing.end(decision);
  }

  void languageChanged(LanguageServer server) {
    origins
        .values()
        .removeIf(origin ->
            origin.generation() != server.connectionGeneration()
                || server.state() == LanguageServer.State.STOPPED);
    receipts
        .values()
        .removeIf(receipt ->
            receipt.generation() != server.connectionGeneration()
                || server.state() == LanguageServer.State.STOPPED);
    if (offered == null && reviewing == null) return;
    long generation = server.connectionGeneration();
    if (offered != null
        && (offered.generation != generation || server.state() == LanguageServer.State.STOPPED))
      offered.end("discarded");
    if (reviewing != null
        && (reviewing.generation != generation || server.state() == LanguageServer.State.STOPPED))
      reviewing.end("discarded");
  }

  void discardAll() {
    origins.clear();
    receipts.clear();
    if (offered != null) offered.end("discarded");
    if (reviewing != null) reviewing.end("discarded");
  }

  public final class Data implements Jobs.ProposedData {
    private final String component;
    private final String job;
    private final JobClient.Result result;
    private final Origin origin;
    private final long generation;
    private final Set<Consumer<String>> listeners = new LinkedHashSet<>();
    private volatile boolean pending = true;
    private @Nullable Callable<Jobs.Preview> preparation;
    private @Nullable Runnable endPresentation;

    private Data(Origin origin, JobClient.Result result) {
      this.origin = origin;
      this.component = origin.component();
      this.generation = origin.generation();
      this.result = result;
      this.job = result.job();
    }

    @Override
    public byte[] read(int maxBytes) throws IOException {
      var offer = decode();
      if (offer.solved().isEmpty()) throw new IOException("This survey proposes no solved file.");
      return staged(offer.solved().getFirst().file(), maxBytes);
    }

    @Override
    public List<String> files() throws IOException {
      return proposedFiles().stream().map(artifact -> sitePath(artifact.to())).toList();
    }

    @Override
    public byte[] read(String file, int maxBytes) throws IOException {
      var proposed =
          proposedFiles().stream()
              .filter(artifact -> sitePath(artifact.to()).equals(file))
              .findFirst()
              .orElseThrow(() ->
                  new IllegalArgumentException("This result proposes no file at " + file + "."));
      return staged(proposed, maxBytes);
    }

    /// The data files of a survey's offer, checked as accepting it checks them. A solve has none.
    private List<SolverOffer.Artifact> proposedFiles() throws IOException {
      return decode().data();
    }

    private SolverOffer decode() throws IOException {
      if (EventQueue.isDispatchThread())
        throw new IllegalStateException("Read proposed data on a background thread.");
      requirePending();
      var request =
          new SolverOffer.Request(job, component, origin.binding(), result, origin.survey());
      var world = scope.world();
      return world == null
          ? SolverOffer.decode(scope.root(), request)
          : SolverOffer.decode(world, request);
    }

    private String sitePath(Path file) {
      var world = scope.world();
      if (world == null) return SitePath.slashed(file);
      var assembly = Path.of(world.assembly());
      if (!file.startsWith(assembly.resolve("data")))
        throw new IllegalArgumentException("Data outside the open assembly.");
      return SitePath.slashed(assembly.relativize(file));
    }

    /// The bytes of one staged file, as long as they are the ones the engine offered.
    private byte[] staged(SolverOffer.Artifact artifact, int maxBytes) throws IOException {
      var root = scope.root().toRealPath();
      var observed = SitePath.observe(root, artifact.from());
      if (observed == null)
        throw new IOException("The proposed file is missing. " + origin.again());
      if (scope.world() != null)
        SitePath.requireSingleLink(root.resolve(artifact.from()), artifact.from());
      var bytes = ConfinedFiles.readBytes(root.resolve(artifact.from()), maxBytes);
      observed.verify();
      try {
        var actual = MessageDigest.getInstance("SHA-256").digest(bytes);
        if (!artifact.fingerprint().equals("sha256:" + HexFormat.of().formatHex(actual)))
          throw new IOException("The proposed file changed. " + origin.again());
      } catch (NoSuchAlgorithmException impossible) {
        throw new AssertionError(impossible);
      }
      requirePending();
      return bytes;
    }

    private void requirePending() {
      if (!pending)
        throw new ExtensionCalls.Refusal("The job no longer has an undecided proposal.");
    }

    @Override
    public boolean pending() {
      requireEdt();
      return pending;
    }

    @Override
    public Registration onDecision(Consumer<String> listener) {
      requireEdt();
      requirePending();
      Consumer<String> subscription = listener::accept;
      listeners.add(subscription);
      return () -> {
        requireEdt();
        listeners.remove(subscription);
      };
    }

    @Override
    public void preparePreview(Callable<Jobs.Preview> prepare) {
      requireEdt();
      requirePending();
      if (this != offered || preparation != null)
        throw new IllegalStateException("Supply one preview while the job result is offered.");
      preparation = Objects.requireNonNull(prepare);
    }

    @Nullable Callable<Jobs.Preview> preparation() {
      var prepare = preparation;
      if (prepare == null) return null;
      return () -> {
        // A queued preparation can reach the worker after this offer has been retired.
        requirePending();
        return prepare.call();
      };
    }

    /// The workspace can release this subscription before the extension's proposal ends.
    Registration onPresentationEnd(Runnable callback) {
      requireEdt();
      requirePending();
      endPresentation = callback;
      return () -> {
        requireEdt();
        if (endPresentation == callback) endPresentation = null;
      };
    }

    public void release() {
      listeners.clear();
      end("discarded");
    }

    private void end(String decision) {
      if (!pending) return;
      pending = false;
      preparation = null;
      if (offered == this) offered = null;
      if (reviewing == this) reviewing = null;
      // A decision listener can enter a nested event loop. Retire the Studio comparison before
      // extension code runs so the ended data cannot still be selected there.
      var presentation = endPresentation;
      endPresentation = null;
      try {
        if (presentation != null) presentation.run();
      } finally {
        // The editor still owns its write reservation here. Let the review close and the
        // editor publish the new files before a module can propose a second edit.
        if ("accepted".equals(decision) && scope.world() != null && origin.survey() != null)
          EventQueue.invokeLater(() -> notifyDecision(decision));
        else notifyDecision(decision);
      }
    }

    private void notifyDecision(String decision) {
      for (var listener : List.copyOf(listeners)) {
        if (listeners.remove(listener))
          ExtensionCalls.run(component, "job review decision", () -> listener.accept(decision));
      }
    }
  }

  private static void requireEdt() {
    if (!EventQueue.isDispatchThread())
      throw new IllegalStateException("Review subscriptions belong on the event dispatch thread.");
  }
}
