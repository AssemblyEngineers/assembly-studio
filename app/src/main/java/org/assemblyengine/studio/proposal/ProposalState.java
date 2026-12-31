package org.assemblyengine.studio.proposal;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.checkpoint.CheckpointStore.Replay;
import org.assemblyengine.studio.checkpoint.FileChange;
import org.assemblyengine.studio.contracts.DurableFiles;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.proposal.Proposal.Acceptance;
import org.assemblyengine.studio.proposal.Proposal.NamedSource;
import org.jspecify.annotations.Nullable;

/// Review metadata is committed separately from the checkpoint store. Bind the saved review and its
/// decisions to their checkpoint before using them. Dropping an unused draft changes the store
/// first, so a restart can also find the preceding checkpoint with the draft's metadata.
record ProposalState(
    long checkpoint,
    boolean open,
    boolean undoable,
    boolean manual,
    boolean agent,
    @Nullable NamedSource source,
    List<String> acceptedSolve,
    Prior prior,
    Map<String, Decision> decisions,
    long replayBefore,
    @Nullable Closing closing) {
  /// A close that is about to publish the checkpoint numbered `checkpoint`. The store and this
  /// record are two files, so the record says what the open review becomes if only the store was
  /// written: closed, with an accept to undo.
  ///
  /// @param agent whether the closing review is of an agent's changes
  record Closing(long checkpoint, boolean agent) {}

  record Decision(boolean kept, String digest, FileChange.Kind kind, long saved) {}

  /// The history an unused agent turn or extension draft can give back.
  record Prior(long checkpoint, boolean undoable, @Nullable NamedSource source) {
    static final Prior NONE = new Prior(0, false, null);
  }

  ProposalState {
    acceptedSolve = List.copyOf(acceptedSolve);
    decisions = Collections.unmodifiableMap(new LinkedHashMap<>(decisions));
  }

  static ProposalState read(Path state, @Nullable WorldFormat world) throws IOException {
    try {
      var json = Json.object(Objects.requireNonNull(Json.read(state)));
      var prior =
          new Prior(
              number(json.get("prior_checkpoint")),
              Boolean.TRUE.equals(json.get("prior_undo")),
              readSource(json.get("prior_source")));
      return new ProposalState(
          number(json.get("checkpoint")),
          Boolean.TRUE.equals(json.get("open")),
          Boolean.TRUE.equals(json.get("undo")),
          Boolean.TRUE.equals(json.get("manual")),
          Boolean.TRUE.equals(json.get("agent")),
          readSource(json.get("source")),
          readAcceptedSolve(json.get("accepted_solve"), world),
          prior,
          readDecisions(json.get("decisions")),
          number(json.get("replay_before")),
          readClosing(json.get("closing")));
    } catch (RuntimeException unreadable) {
      throw new IOException("The proposal state is unreadable: " + state, unreadable);
    }
  }

  private static long number(@Nullable Object value) {
    return value instanceof Long id ? id : 0;
  }

  boolean reviews(long current) {
    return open && current != 0 && checkpoint == current;
  }

  /// Keep the metadata anchored to the accepted side before the store journals any replay. The
  /// store decides which side is current, so either direction can recover this same source.
  static ProposalState forReplay(Acceptance acceptance) {
    return new ProposalState(
        acceptance.files().after().id(),
        false,
        true,
        acceptance.solve(),
        acceptance.agent(),
        acceptance.source(),
        acceptance.solveFiles(),
        Prior.NONE,
        Map.of(),
        acceptance.files().before().id(),
        null);
  }

  ProposalState closingAt(long next, boolean closingAgent) {
    return new ProposalState(
        checkpoint,
        open,
        undoable,
        manual,
        agent,
        source,
        acceptedSolve,
        prior,
        decisions,
        replayBefore,
        new Closing(next, closingAgent));
  }

  boolean describes(Replay held) {
    return !open
        && undoable
        && acceptedSolve.isEmpty()
        && checkpoint == held.after().id()
        && replayBefore == held.before().id();
  }

  ProposalState resume(long current, boolean hasPrevious) {
    if (publishedClose(current)) return closedByClose(current, hasPrevious);
    if (current != 0 && current == checkpoint) {
      if (open) return this;
      return closed(current, undoable && hasPrevious, manual, source, acceptedSolve);
    }
    if (current != 0 && current == prior.checkpoint()) {
      return closed(
          current, prior.undoable() && hasPrevious, manual, prior.source(), acceptedSolve);
    }
    if (solveUndone(current, hasPrevious)) {
      return closed(current, false, true, null, List.of());
    }
    // Older turns recorded the right to undo but did not record the retained checkpoint id.
    // They can recover an ordinary undo, never a solve path or a named extension.
    boolean legacyUndo = prior.checkpoint() == 0 && prior.undoable();
    return closed(current, hasPrevious && (undoable || legacyUndo), false, null, List.of());
  }

  /// A solve Undo returns to a manual checkpoint with no held Review.
  private boolean solveUndone(long current, boolean hasPrevious) {
    return current != 0 && current == replayBefore && !hasPrevious && !acceptedSolve.isEmpty();
  }

  private boolean publishedClose(long current) {
    return closing != null && current != 0 && current == closing.checkpoint();
  }

  /// The close this record announced was published, and the record after it was not written.
  private ProposalState closedByClose(long current, boolean hasPrevious) {
    // Only publishedClose() leads here, and it has seen the record.
    var closing = Objects.requireNonNull(this.closing);
    var origin = closing.agent() ? null : source;
    return new ProposalState(
        current,
        false,
        hasPrevious,
        false,
        closing.agent(),
        origin,
        List.of(),
        Prior.NONE,
        Map.of(),
        0,
        null);
  }

  private ProposalState closed(
      long current, boolean undo, boolean saved, @Nullable NamedSource origin, List<String> solve) {
    return new ProposalState(
        current,
        false,
        undo,
        saved,
        agent,
        undo ? origin : null,
        undo ? solve : List.of(),
        Prior.NONE,
        Map.of(),
        0,
        null);
  }

  private static List<String> readAcceptedSolve(
      @Nullable Object value, @Nullable WorldFormat world) {
    if (!(value instanceof List<?> paths)) return List.of();
    var accepted = paths.stream().map(String.class::cast).toList();
    if (!accepted.isEmpty() && !acceptedFirst(accepted.getFirst(), world))
      throw new IllegalArgumentException("Invalid accepted solve result path");
    return accepted;
  }

  /// The first file of an accepted result: a solved file, a survey's data file or a design file.
  private static boolean acceptedFirst(String path, @Nullable WorldFormat world) {
    if (world != null) {
      var assembly = Path.of(world.assembly());
      var file = Path.of(path);
      if (!file.startsWith(assembly) || file.equals(assembly)) return false;
      var local = assembly.relativize(file);
      var name = SitePath.slashed(local);
      return SolverOffer.DATA.matcher(name).matches()
          || ProposedFiles.dataPath(name)
          || SolverOffer.worldDesign(local);
    }
    return SolverOffer.DATA.matcher(path).matches()
        || ProposedFiles.dataPath(path)
        || !path.isEmpty() && SolverOffer.designPath(Path.of(path));
  }

  private static @Nullable Closing readClosing(@Nullable Object value) {
    if (value == null) return null;
    var closing = Json.object(value);
    return new Closing(
        number(closing.get("checkpoint")), Boolean.TRUE.equals(closing.get("agent")));
  }

  private static @Nullable NamedSource readSource(@Nullable Object value) {
    if (value == null) return null;
    var source = Json.object(value);
    return new NamedSource(
        Objects.requireNonNull((String) source.get("title")),
        Objects.requireNonNull((String) source.get("extension")));
  }

  private static Map<String, Decision> readDecisions(@Nullable Object value) {
    if (!(value instanceof Map<?, ?> rows)) return Map.of();
    var result = new LinkedHashMap<String, Decision>();
    for (var entry : rows.entrySet()) {
      var item = Json.object(Objects.requireNonNull(entry.getValue()));
      result.put(
          (String) entry.getKey(),
          new Decision(
              Boolean.TRUE.equals(item.get("kept")),
              // Studio writes one with every decision. A record without it matches no file.
              Objects.requireNonNullElse((String) item.get("digest"), ""),
              FileChange.Kind.valueOf(Objects.requireNonNull((String) item.get("kind"))),
              Objects.requireNonNull((Long) item.get("saved"))));
    }
    return result;
  }

  private static Map<String, String> describe(NamedSource source) {
    return Map.of("title", source.title(), "extension", source.extension());
  }

  void write(Path state) throws IOException {
    var rows = new LinkedHashMap<String, Object>();
    if (open)
      decisions.forEach((path, d) ->
          rows.put(
              path,
              Map.of(
                  "kept",
                  d.kept(),
                  "digest",
                  d.digest(),
                  "kind",
                  d.kind().name(),
                  "saved",
                  d.saved())));
    var record = new LinkedHashMap<String, Object>();
    record.put("open", open);
    record.put("checkpoint", checkpoint);
    record.put("undo", undoable);
    if (replayBefore != 0) record.put("replay_before", replayBefore);
    record.put("prior_undo", prior.undoable());
    if (open && prior.checkpoint() != 0) {
      record.put("prior_checkpoint", prior.checkpoint());
      var before = prior.source();
      if (before != null) record.put("prior_source", describe(before));
    }
    record.put("accepted_solve", acceptedSolve);
    if (source != null) record.put("source", describe(source));
    record.put("manual", manual);
    record.put("agent", agent);
    record.put("decisions", rows);
    if (closing != null)
      record.put("closing", Map.of("checkpoint", closing.checkpoint(), "agent", closing.agent()));
    var text = Json.encode(record) + "\n";
    // The state file is always a name inside the site's folder.
    var folder = Objects.requireNonNull(state.getParent());
    Files.createDirectories(folder);
    var temporary = Files.createTempFile(folder, state.getFileName().toString(), ".tmp");
    try {
      Files.writeString(temporary, text, StandardCharsets.UTF_8);
      DurableFiles.force(temporary);
      DurableFiles.replace(temporary, state);
    } finally {
      Files.deleteIfExists(temporary);
    }
  }
}
