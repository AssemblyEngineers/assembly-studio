package org.assemblyengine.studio.lsp;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.ObjLongConsumer;
import org.assemblyengine.studio.contracts.FindingCells;
import org.assemblyengine.studio.contracts.SourceLines;
import org.jspecify.annotations.Nullable;

/// Studio's language-service model for recorded and live services.
///
/// Collection-valued results are immutable snapshots, so producer buffers cannot change a result
/// after delivery.
///
/// Positions are 0-based, as in LSP. File paths are relative to the site root and use `/`. Queries
/// return what the server last reported and do not block, so callers may ask on every repaint.
public interface LanguageServer extends AutoCloseable {
  /// Changes whenever a connection is replaced or restarted.
  default long connectionGeneration() {
    return 0;
  }

  /// Opens a full document buffer.
  default void openDocument(Path file, String text) {}

  /// Replaces an open document buffer.
  default void changeDocument(Path file, String text) {}

  /// Reports that the open document was saved, and the text Studio wrote, so the watcher's later
  /// report of those same bytes is known as Studio's own write rather than a change on disk.
  default void saveDocument(Path file, String savedText) {}

  /// The site-scoped record of disk writes shared by the editor and the Engine watcher.
  default SavedDocumentWrites savedDocumentWrites() {
    return SavedDocumentWrites.UNTRACKED;
  }

  /// Dates the site's design files and kits in [#savedDocumentWrites], off the calling thread, and
  /// reports to the engine those it was not told of as they are now. Call as a run starts and
  /// before the engine is asked, and time the run from its completion. Returns the reported files,
  /// relative to the site with forward slashes.
  default CompletableFuture<List<String>> dateDesigns() {
    return CompletableFuture.completedFuture(List.of());
  }

  /// Reports a tracked write when the editor publishes its save. The file identifies the open
  /// buffer, which may have a different path from the disk target. A file with no open document,
  /// such as a kit in a text tab, reaches the Engine as a changed file.
  default void publishDocumentSave(Path file, String text) {
    saveDocument(file, text);
  }

  /// Reports disk changes to the language service.
  default void watchedFilesChanged() {}

  /// Reports site files Studio wrote itself, other than by saving an open document, given relative
  /// to the site or inside it. The engine hears of them at once, as a watched change, instead of
  /// when the site watcher next polls, and the watcher's later report of the same design source
  /// bytes is dropped. Every file named is reported, so leave out a save already sent as
  /// [#saveDocument]. Call this once the open tabs hold the text written, so the check never pairs
  /// new disk text with an older buffer.
  default void filesWritten(List<Path> files) {}

  enum FileEvent {
    CREATED(1),
    CHANGED(2),
    DELETED(3);

    final int wire;

    FileEvent(int wire) {
      this.wire = wire;
    }
  }

  /// Reports a specific local file Studio just saved or restored, before asking for new facts.
  default void watchedFileChanged(Path file, FileEvent event) {}

  /// Removes an open document overlay.
  default void closeDocument(Path file) {}

  /// Issues an asynchronous protocol request.
  default CompletableFuture<Object> request(String method, @Nullable Map<String, Object> params) {
    return CompletableFuture.failedFuture(new UnsupportedOperationException(method));
  }

  /// As [#request], for one of a stream of requests a view keeps making in the background, such as
  /// the tiles and cells of the 3D view. The stream may hold only some of the connection's places
  /// for unanswered requests, so a request someone waits on, such as the cells a checkpoint keeps,
  /// always finds one.
  default CompletableFuture<Object> backgroundRequest(
      String method, @Nullable Map<String, Object> params) {
    return request(method, params);
  }

  /// Issues a request only on the connection previously identified by [#connectionGeneration].
  /// Implementations that can replace a connection must check while capturing its transport.
  default CompletableFuture<Object> request(
      String method, @Nullable Map<String, Object> params, long expectedGeneration) {
    return connectionGeneration() == expectedGeneration
        ? request(method, params)
        : CompletableFuture.failedFuture(new EngineRestartedException());
  }

  /// The operation was not sent because its connection was already replaced.
  final class EngineRestartedException extends IllegalStateException {
    public EngineRestartedException() {
      super("The engine restarted, so Studio didn’t send this.");
    }
  }

  /// Sends a notification, which has no reply. A notification with a `coalesceKey` replaces an
  /// unsent one of the same key, so a stream of drags writes only the latest position of each
  /// point. Callers whose messages must not pass one another give them different keys. Returns
  /// false when nothing was queued, because the connection is not ready or its queue is full.
  default boolean notify(String method, Map<String, Object> params, Object coalesceKey) {
    return false;
  }

  /// Sends a notification only on the connection previously identified by [#connectionGeneration],
  /// and returns false without sending it on any other. Implementations that can replace a
  /// connection must check while capturing its transport.
  default boolean notify(
      String method, Map<String, Object> params, Object coalesceKey, long expectedGeneration) {
    return connectionGeneration() == expectedGeneration && notify(method, params, coalesceKey);
  }

  /// Registers a listener for a notification `ae serve` sends, and returns what removes it. It runs
  /// on the connection's reader thread, in the order the notifications arrive, and a listener that
  /// touches Swing must move to the event dispatch thread itself. A listener that throws loses that
  /// one notification and nothing else. Listeners stay across a restart.
  default Runnable subscribe(String method, Consumer<Map<String, @Nullable Object>> listener) {
    return () -> {};
  }

  /// As [#subscribe], also giving the listener the [#connectionGeneration] of the connection the
  /// notification was read from, so ids in it can be matched to the connection that issued them.
  /// Implementations that can replace a connection pass the generation they checked the
  /// notification against, not the one current when the listener runs.
  default Runnable subscribeWithGeneration(
      String method, ObjLongConsumer<Map<String, @Nullable Object>> listener) {
    return subscribe(method, params -> listener.accept(params, connectionGeneration()));
  }

  /// Chooses the stored snapshot and registry dump the service compiles against, with
  /// `ae/setContext`. The future holds the context the service accepted, or fails with the refusal
  /// that left the context as it was.
  default CompletableFuture<LanguageContext> setContext(
      LanguageContext.Change snapshot, LanguageContext.Change registry) {
    return CompletableFuture.failedFuture(new UnsupportedOperationException("ae/setContext"));
  }

  /// The context the service last accepted, or empty while none was chosen in this connection.
  default Optional<LanguageContext> context() {
    return Optional.empty();
  }

  /// The context chosen for this site: the accepted one, or while a connection starts, the one it
  /// selects again once the engine is ready. Empty when none was chosen.
  default Optional<LanguageContext> chosenContext() {
    return context();
  }

  /// A short sentence for a stop the service reported, such as a compile that ran past its limit,
  /// or empty when there is nothing to tell. It clears when a compile publishes again.
  default Optional<String> notice() {
    return Optional.empty();
  }

  /// Why the engine refused to start, when it said so in a message for people. Empty when it
  /// started, and when it failed without one, as an engine that crashed does.
  default Optional<Refusal> refusal() {
    return Optional.empty();
  }

  /// False when the engine refused to start for a reason that starting it again can't change, so
  /// nothing offers to.
  default boolean restartCanHelp() {
    return refusal().map(Refusal::restartCanHelp).orElse(true);
  }

  /// An engine's own reason for not starting. `details` is the error's code and data, as the exit
  /// output keeps them.
  record Refusal(String message, String details, boolean restartCanHelp) {}

  /// A stop of the design checks, as `ae/compile/stopped` or a `Compile stopped` refusal reports
  /// it.
  ///
  /// @param sentence what happened, for the user
  /// @param reason the engine's `reason`, such as `time_limit`, or null when it gave none
  /// @param retry whether asking again starts the check, without a restart
  record CheckStop(String sentence, @Nullable String reason, boolean retry) {}

  /// The stop of the check of the inputs chosen now, or empty when that check was not stopped. A
  /// stopped tool or job is not one, and neither is a stop from before the inputs were chosen: a
  /// newly accepted choice is checked afresh.
  default Optional<CheckStop> checkStop() {
    return Optional.empty();
  }

  /// Why a restarted service could not choose again the world snapshot and block list the last
  /// process had, or empty when it chose them, is still asking, or had none to choose. Until files
  /// are chosen it checks the design with none, so what it says of the design is not of the site's
  /// files.
  default Optional<Throwable> savedInputFailure() {
    return Optional.empty();
  }

  /// Whether a restarted service is asking for the files the last process had, and has not
  /// answered.
  default boolean selectingSavedInputs() {
    return false;
  }

  /// A stored input the last process had chosen.
  enum SavedInput {
    SNAPSHOT,
    BLOCK_LIST
  }

  /// The first input the last process had that the files chosen now leave out, as when the builder
  /// chose another world snapshot after the saved one was refused and the block list stays
  /// unchosen. Until it is chosen, a check says nothing of an error typed over, so waiting for one
  /// does nothing. An input the builder cleared is not one.
  default Optional<SavedInput> unchosenSavedInput() {
    return Optional.empty();
  }

  /// Whether the service is still starting after longer than it usually takes. Studio keeps
  /// waiting, and says so, until it gives up and stops.
  default boolean startingSlowly() {
    return false;
  }

  /// Stops this service and releases its resources.
  @Override
  default void close() {}

  /// Where the server is, which decides how far the editor can trust what it shows.
  enum State {
    /// Running with the site bound, so diagnostics and elements are current.
    READY,
    /// The latest compile has findings or the retained elements are stale.
    PAUSED,
    /// Starting or restarting the service.
    RELOADING,
    /// The process exited. What Studio shows is the last it received.
    STOPPED,
    /// No language service is connected, so there are no results to trust.
    UNAVAILABLE
  }

  /// A finding on a design file.
  ///
  /// The `code` and `message` are the values the service reports. The `cause` and optional member
  /// in `name` come from diagnostic data.
  ///
  /// @param file the file's path relative to the site root
  /// @param line the 0-based line of the finding
  /// @param start the 0-based column where the finding starts
  /// @param end the 0-based column where it ends, exclusive
  /// @param severity the LSP severity: 1 is an error, 2 a warning
  /// @param cells the world cells the finding points at, from its data, or none
  /// @param repairLocation the checked source location for presentation, when the engine gives one
  record Diagnostic(
      String file,
      int line,
      int start,
      int end,
      int severity,
      String code,
      @Nullable String name,
      @Nullable String cause,
      String message,
      FindingCells cells,
      String step,
      String fixTitle,
      @Nullable String namedPart,
      boolean positioned,
      @Nullable String standing,
      @Nullable ChoiceSource choiceSource,
      @Nullable RepairLocation repairLocation,
      Evidence evidence) {
    public record Evidence(
        int endLine, String primaryLabel, List<FindingPlace> related, @Nullable String source) {
      public Evidence {
        related = List.copyOf(related);
      }

      @Override
      public String toString() {
        // Neither the captured buffer nor the text behind any link belongs in a description.
        return endLine + " " + primaryLabel + " " + related;
      }
    }

    public int endLine() {
      return evidence.endLine();
    }

    public String primaryLabel() {
      return evidence.primaryLabel();
    }

    public List<FindingPlace> related() {
      return evidence.related();
    }

    Diagnostic withRelated(List<FindingPlace> places) {
      return new Diagnostic(
          file,
          line,
          start,
          end,
          severity,
          code,
          name,
          cause,
          message,
          cells,
          step,
          fixTitle,
          namedPart,
          positioned,
          standing,
          choiceSource,
          repairLocation,
          new Evidence(endLine(), primaryLabel(), places, evidence.source()));
    }

    public boolean matchesSource(String text) {
      return evidence.source() == null || evidence.source().equals(text);
    }

    public Diagnostic(
        String file,
        int line,
        int start,
        int end,
        int severity,
        String code,
        @Nullable String name,
        @Nullable String cause,
        String message,
        FindingCells cells,
        String step,
        String fixTitle,
        @Nullable String namedPart,
        boolean positioned,
        @Nullable String standing,
        @Nullable ChoiceSource choiceSource,
        @Nullable RepairLocation repairLocation) {
      this(
          file,
          line,
          start,
          end,
          severity,
          code,
          name,
          cause,
          message,
          cells,
          step,
          fixTitle,
          namedPart,
          positioned,
          standing,
          choiceSource,
          repairLocation,
          new Evidence(line, "", List.of(), null));
    }

    public Diagnostic {
      if (cells == null) cells = FindingCells.none();
      step = step == null ? "" : step;
      fixTitle = fixTitle == null ? "" : fixTitle;
    }

    /// The offending source token from the open document version that reported it.
    public record ChoiceSource(String literal, int version) {}

    /// A range in zero-based UTF-16 coordinates, with an exclusive end.
    public record SourceRange(int line, int start, int endLine, int end) {
      public SourceRange(int line, int start, int end) {
        this(line, start, line, end);
      }

      public boolean ordered() {
        return line >= 0
            && start >= 0
            && end >= 0
            && (endLine > line || endLine == line && end >= start);
      }

      public int endOffsetIn(String text) {
        return SourceLines.offset(text, endLine, end);
      }

      /// The start offset, or -1 when the range falls outside the text or splits a surrogate pair.
      public int offsetIn(String text) {
        if (!ordered()) return -1;
        int offset = SourceLines.offset(text, line, start);
        return offset >= 0 && endOffsetIn(text) >= offset ? offset : -1;
      }
    }

    /// The Engine finding's range, used when matching and requesting code actions.
    public SourceRange primaryRange() {
      return new SourceRange(line, start, endLine(), end);
    }

    /// The range to show beside the finding when no editor buffer is being consulted.
    public SourceRange displayRange() {
      return repairLocation == null ? primaryRange() : repairLocation.range();
    }

    /// Uses the repair range only in the same source text it was checked against.
    public SourceRange displayRange(@Nullable String text) {
      return repairLocation != null && repairLocation.matches(text)
          ? repairLocation.range()
          : primaryRange();
    }

    public Diagnostic(
        String file,
        int line,
        int start,
        int end,
        int severity,
        String code,
        @Nullable String name,
        @Nullable String cause,
        String message,
        FindingCells cells,
        String step,
        String fixTitle,
        @Nullable String namedPart,
        boolean positioned,
        @Nullable String standing,
        @Nullable ChoiceSource choiceSource) {
      this(
          file,
          line,
          start,
          end,
          severity,
          code,
          name,
          cause,
          message,
          cells,
          step,
          fixTitle,
          namedPart,
          positioned,
          standing,
          choiceSource,
          null);
    }

    public Diagnostic(
        String file,
        int line,
        int start,
        int end,
        int severity,
        String code,
        @Nullable String name,
        @Nullable String cause,
        String message,
        FindingCells cells,
        String step,
        String fixTitle,
        @Nullable String namedPart,
        boolean positioned,
        @Nullable String standing) {
      this(
          file,
          line,
          start,
          end,
          severity,
          code,
          name,
          cause,
          message,
          cells,
          step,
          fixTitle,
          namedPart,
          positioned,
          standing,
          null);
    }

    public Diagnostic(
        String file,
        int line,
        int start,
        int end,
        int severity,
        String code,
        @Nullable String name,
        @Nullable String cause,
        String message,
        FindingCells cells,
        String step,
        String fixTitle,
        @Nullable String namedPart,
        boolean positioned) {
      this(
          file,
          line,
          start,
          end,
          severity,
          code,
          name,
          cause,
          message,
          cells,
          step,
          fixTitle,
          namedPart,
          positioned,
          null);
    }

    public Diagnostic(
        String file,
        int line,
        int start,
        int end,
        int severity,
        String code,
        @Nullable String name,
        @Nullable String cause,
        String message,
        FindingCells cells,
        String step,
        String fixTitle) {
      this(
          file, line, start, end, severity, code, name, cause, message, cells, step, fixTitle, null,
          true);
    }

    public Diagnostic(
        String file,
        int line,
        int start,
        int end,
        int severity,
        String code,
        @Nullable String name,
        @Nullable String cause,
        String message,
        FindingCells cells) {
      this(file, line, start, end, severity, code, name, cause, message, cells, "", "");
    }

    /// A diagnostic that points at no world cell.
    public Diagnostic(
        String file,
        int line,
        int start,
        int end,
        int severity,
        String code,
        @Nullable String name,
        @Nullable String cause,
        String message) {
      this(file, line, start, end, severity, code, name, cause, message, FindingCells.none());
    }

    /// Offset of the finding's single-line range, or -1 if that range no longer fits.
    public static int sourceOffset(String text, int line, int start, int end) {
      if (line < 0 || start < 0 || end < start) return -1;
      int at = 0;
      for (int i = 0; i < line; i++) {
        int newline = text.indexOf('\n', at);
        if (newline < 0) return -1;
        at = newline + 1;
      }
      int newline = text.indexOf('\n', at);
      if (newline < 0) newline = text.length();
      if (newline > at && text.charAt(newline - 1) == '\r') newline--;
      return end <= newline - at ? at + start : -1;
    }

    /// Checks both the reported literal and the key directly before it, not the stale row value.
    public boolean currentChoice(String text, String member, long version) {
      if (choiceSource == null || version != choiceSource.version() || !member.equals(namedPart))
        return false;
      String literal = choiceSource.literal();
      int at = sourceOffset(text, line, start, end);
      if (at < 0 || literal.length() != end - start || !text.startsWith(literal, at)) return false;
      return assignedTo(text, member, at);
    }

    private static boolean assignedTo(String text, String member, int valueOffset) {
      int equals = previousNonWhitespace(text, valueOffset);
      if (equals < 0 || text.charAt(equals) != '=') return false;
      int key = previousNonWhitespace(text, equals) + 1 - member.length();
      return key >= 0
          && text.startsWith(member, key)
          && (key == 0 || !Character.isJavaIdentifierPart(text.charAt(key - 1)));
    }

    private static int previousNonWhitespace(String text, int offset) {
      int cursor = offset - 1;
      while (cursor >= 0 && Character.isWhitespace(text.charAt(cursor))) cursor--;
      return cursor;
    }

    /// Whether the severity is the LSP error level, 1.
    public boolean error() {
      return severity == 1;
    }

    /// Whether this reports a successful result that needs no change, such as a solve whose cells
    /// are already in place. The engine words it as a warning, but nothing is wrong, so it is never
    /// counted, marked in the source or listed as a finding; see [LanguageServer#outcomes].
    public boolean outcome() {
      return "AE5007".equals(code) && "nothing_written".equals(cause);
    }
  }

  /// A finding from a recorded plan result, distinct from the editor's compile diagnostics.
  ///
  /// @param severity the severity word the engine uses: `error` or `warning`
  /// @param place where the finding applies, such as a plan id, when it has no file position
  /// @param cells the world cells the finding points at, or none
  record PlanFinding(
      String code,
      String name,
      String cause,
      String severity,
      String message,
      String place,
      FindingCells cells) {
    public PlanFinding {
      if (cells == null) cells = FindingCells.none();
    }

    /// A plan finding that points at no world cell.
    public PlanFinding(
        String code, String name, String cause, String severity, String message, String place) {
      this(code, name, cause, severity, message, place, FindingCells.none());
    }
  }

  /// An element in a bound site.
  ///
  /// @param component the id of the kernel or extension that owns the element's kind
  /// @param path the file the element is declared in
  /// @param first the 0-based first line of the element's block
  /// @param last the 0-based last line of the element's block
  /// @param box the cells the element covers, or null when lowering refused it
  /// @param firstCharacter the 0-based UTF-16 column where the declaration starts, or 0 for a
  ///   line-only listing
  /// @param endCharacter the exclusive UTF-16 column on the last line, or `Integer.MAX_VALUE` for a
  ///   line-only listing
  /// @param taken the later elements that took cells from this one, or empty when it lost none
  record Element(
      String name,
      String kind,
      String component,
      String path,
      int first,
      int last,
      @Nullable Box box,
      int firstCharacter,
      int endCharacter,
      List<Taken> taken) {
    public Element {
      taken = List.copyOf(taken);
    }

    public Element(
        String name,
        String kind,
        String component,
        String path,
        int first,
        int last,
        @Nullable Box box) {
      this(name, kind, component, path, first, last, box, 0, Integer.MAX_VALUE);
    }

    public Element(
        String name,
        String kind,
        String component,
        String path,
        int first,
        int last,
        @Nullable Box box,
        int firstCharacter,
        int endCharacter) {
      this(name, kind, component, path, first, last, box, firstCharacter, endCharacter, List.of());
    }

    /// How many cells this element lost to later elements, over all of them.
    public long takenCells() {
      return taken.stream().mapToLong(Taken::cells).sum();
    }

    public boolean contains(Diagnostic d) {
      return d.positioned() && path.equals(d.file()) && containsPosition(d.line(), d.start());
    }

    /// Whether a 0-based UTF-16 position is inside the half-open declaration span.
    public boolean containsPosition(long line, long character) {
      return first <= line
          && line <= last
          && (line != first || firstCharacter <= character)
          && (line != last || character < endCharacter);
    }
  }

  /// Cells an element lost to a later element in the same file.
  ///
  /// @param by the name of the element that took them
  /// @param cells how many cells it took, at least 1
  record Taken(String by, int cells) {}

  /// A box of cells by its two corners, each inclusive.
  record Box(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {}

  /// A run of `length` cells along X from `x`, at one `y` and `z`, with one role and one block id.
  ///
  /// @param role `write` to set the cells, `clear` to empty them, or `adopt` to keep what the world
  ///   holds and own the cells
  /// @param block the block id the cells get, or null for an `adopt` run
  /// @param takenBy the later element that took these cells from this one, or null when the element
  ///   keeps them
  record Run(
      int y,
      int z,
      int x,
      int length,
      String role,
      @Nullable String block,
      @Nullable String takenBy) {
    public Run(int y, int z, int x, int length, String role, @Nullable String block) {
      this(y, z, x, length, role, block, null);
    }

    /// The X of the last cell in the run, inclusive.
    public int lastX() {
      return x + length - 1;
    }
  }

  /// One element's cells, with the file and element versions they were computed from.
  ///
  /// @param versions the version of each input, by path, so a caller can tell whether the cells are
  ///   older than what the editor holds
  record ElementCells(String element, Map<String, Integer> versions, List<Run> runs) {
    public ElementCells {
      versions = Map.copyOf(versions);
      runs = List.copyOf(runs);
    }
  }

  /// A member an element kind accepts in its block.
  ///
  /// @param type the member's type as the extension API names it, such as `integer` or `box`
  /// @param required whether a block of the kind must set the member
  /// @param doc the description the component declares for the member
  record Member(String name, String type, boolean required, String doc) {}

  /// An element kind a block can declare, with the members it accepts.
  ///
  /// @param component the id of the kernel or extension that defines the kind
  /// @param doc the description the component declares for the kind
  record Kind(String name, String component, String doc, List<Member> members) {
    public Kind {
      members = List.copyOf(members);
    }
  }

  /// A component the site's `ae.lock` pins.
  ///
  /// @param kind what the component is, such as `extension` or `block_pack`
  record Component(String id, String version, String kind) {}

  /// A finding code's entry in the engine's catalog, `findings.json`.
  ///
  /// @param remedy what the author can do about the finding
  /// @param explanation why the finding exists
  /// @param owner the id of the kernel or extension that raises the finding
  /// @param concern `quality` or `bookkeeping`, or null when the catalog gives none
  /// @param downgradable whether a design may downgrade the finding from an error to a warning with
  ///   a `downgrade` declaration
  record CatalogEntry(
      String code,
      String name,
      String severity,
      String remedy,
      String explanation,
      String owner,
      @Nullable String concern,
      boolean downgradable) {}

  /// A component change while the registry reloads.
  ///
  /// @param from the version before the reload
  /// @param to the version the reload moves to, equal to `from` for a component kept as is
  /// @param state `loading` while the new version is loading, `kept` for an unchanged component
  record Reload(String id, String from, String to, String state) {}

  /// How the server process ended.
  ///
  /// @param command the command line that was run
  /// @param cwd the directory it ran in
  /// @param status the process exit status
  /// @param stderr the last lines the process wrote to standard error
  record Exit(String command, String cwd, int status, List<String> stderr) {
    public Exit {
      stderr = List.copyOf(stderr);
    }
  }

  /// A completion the server offers.
  ///
  /// @param insert the text that completes the word being typed
  /// @param detail a short type or kind label shown beside the item
  /// @param doc the documentation shown when the item is selected
  /// @param source the display name of the component the item comes from
  /// @param label the name shown in the list
  /// @param required whether the declaration requires this field
  record Completion(
      String insert, String detail, String doc, String source, String label, boolean required) {
    public Completion(String insert, String detail, String doc, String source) {
      this(insert, detail, doc, source, insert, false);
    }
  }

  /// Completions at a place.
  ///
  /// @param items the completions, in the order to show them
  /// @param note why `items` is empty when the server cannot offer any yet, or null when an empty
  ///   list simply means nothing applies
  record Completions(List<Completion> items, @Nullable String note) {
    public Completions {
      items = List.copyOf(items);
    }
  }

  /// The server's current state.
  State state();

  /// Whether an error the engine reported is left out of [#diagnostics] because the builder typed
  /// over its place since, until the engine checks the new text. Nothing says yet whether the error
  /// is gone.
  default boolean holdingBackErrors() {
    return false;
  }

  /// Whether a new design check is in flight, not merely whether the retained drawing is old.
  default boolean checkingDesign() {
    return state() == State.READY && elementsStale();
  }

  /// Changes when the connection requests elements, including when a check publishes its results.
  default long elementsRevision() {
    return 0;
  }

  /// Identifies the latest requested design check within this connection. Refreshes prompted by its
  /// published diagnostics and status do not supersede it.
  default long designCheckRevision() {
    return 0;
  }

  /// Changes on source edits, not on navigation or when saved solve artifacts are updated.
  default long designSourceRevision() {
    return 0;
  }

  /// A completed source check. A failed source check can leave an older binding retained.
  record DesignCheck(long compile, boolean bound) {}

  default Optional<DesignCheck> completedDesignCheck() {
    return Optional.empty();
  }

  /// Whether the latest published compile used the world snapshot and block list chosen now, so its
  /// findings and cells describe them. A compile of other inputs is not a check of these.
  default boolean checkedWithChosenInputs() {
    return true;
  }

  /// Registers a listener to run after anything the server reports has changed.
  ///
  /// The listener is told that something changed, not what. It runs on whichever thread delivers
  /// the change, and a listener that touches Swing must move to the event dispatch thread itself.
  Runnable onChange(Runnable listener);

  /// Effective design text may have changed. Session sources also report disconnected buffer edits.
  default Runnable onDesignChange(Runnable listener) {
    return onChange(listener);
  }

  /// The findings on design files from the latest compile.
  ///
  /// While the server is reloading or stopped these are the findings of the last compile it
  /// finished.
  List<Diagnostic> diagnostics();

  /// What the latest compile reported that is not a problem (see [Diagnostic#outcome]), which
  /// [#diagnostics] leaves out.
  default List<Diagnostic> outcomes() {
    return List.of();
  }

  /// The engine's latest pending solve count, when its status protocol supplies it.
  default OptionalInt pendingSolveCount() {
    return OptionalInt.empty();
  }

  /// The number of the latest compile when its findings and counts answer for the text open now and
  /// no check of it is still out, else empty. A caller that compares two numbers learns whether an
  /// answer is newer than the one it saw.
  default OptionalLong answeredCompile() {
    return OptionalLong.empty();
  }

  /// The findings of the recorded plan result. This transitional demo API does not identify a plan.
  List<PlanFinding> planFindings();

  /// Whether the recorded plan result is stale. This transitional demo API does not identify a
  /// plan.
  boolean planStale();

  /// Text the client has sent for a file that differs from the disk, if any.
  ///
  /// The path is relative to the site root.
  Optional<String> buffer(Path file);

  /// The site's elements, in order by path and then by position in the file.
  List<Element> elements();

  /// The elements a surface shows: [#elements], or while a newly started engine has listed none
  /// yet, the ones the engine before it listed. Switching or restarting the engine is no edit, so
  /// the design's elements, and the one at the caret, stay where they were until it is ready.
  default List<Element> shownElements() {
    return elements();
  }

  /// A stable element identity in one bound snapshot.
  record ElementKey(String path, int line, int character, String snapshot) {}

  /// A unique name resolved in the binding the engine retains for the text Studio last sent, never
  /// coordinates from an older buffer. Findings do not withhold it: the engine decides whether a
  /// request against that binding is admitted.
  default Optional<ElementKey> retainedTarget(String element) {
    return Optional.empty();
  }

  /// Cells for one element, or empty when the service has none to give.
  ///
  /// That happens for an unknown element, an element lowering refused, and while the server is
  /// stopped.
  Optional<ElementCells> elementCells(String element);

  /// A live binding from which a background reader can pull cells in engine order. Recorded
  /// services already hold their cells and need no asynchronous reader.
  default Optional<BoundElementCells> boundElementCells() {
    return Optional.empty();
  }

  interface BoundElementCells {
    List<Element> elements();

    /// Whether the binding still describes the checked design on the connection that supplied it.
    boolean current();

    /// Reads a uniquely named, lowered element. Cancelling the future cancels its request.
    CompletableFuture<Optional<ElementCells>> read(String element);
  }

  /// Whether [#elements] is the last site that bound rather than the current one.
  boolean elementsStale();

  /// The identity of the retained compile [#elements] came from, which the scene's design layer is
  /// requested by, or empty while no compile has bound.
  default Optional<String> elementsSnapshot() {
    return Optional.empty();
  }

  /// The versions [#elements] was computed from, by path.
  Map<String, Integer> elementVersions();

  /// The version of each file the client has sent, by path.
  ///
  /// Comparing this with [#elementVersions] shows which files changed since the elements were
  /// computed.
  Map<String, Integer> fileVersions();

  /// Whether the retained compile describes the files as the client last sent them: a compile has
  /// bound, none is in flight, no file is newer than it, and the latest source check passed.
  /// Findings do not make it stale: the engine marks a settled compile stale whenever it has any, a
  /// pending solve among them, yet it answers members and cells for the files it saw. A source
  /// check that failed is the exception, because the engine then keeps an older binding, even for
  /// an edit made on disk that carries no open version for the versions to differ by.
  default boolean designCurrent() {
    return (state() == State.READY || state() == State.PAUSED)
        && !checkingDesign()
        && elementsSnapshot().isPresent()
        && completedDesignCheck().map(DesignCheck::bound).orElse(true)
        && elementVersions().equals(fileVersions());
  }

  /// The extensions and block packs the site's `ae.lock` pins. The kernel is always present and is
  /// not listed.
  List<Component> components();

  /// Every element kind a block can declare, the kernel's and the components', each with its
  /// members.
  List<Kind> kinds();

  /// The catalog entry for a finding code, or empty when the catalog has no such code.
  Optional<CatalogEntry> catalog(String code);

  /// The component changes of the reload in progress, or none when the server is not reloading.
  List<Reload> reloads();

  /// The demo reload fingerprint, when one is available.
  default String lock() {
    return "";
  }

  /// How the server process ended, or empty while it has not.
  Optional<Exit> exit();

  /// Completions at a place in a design file.
  ///
  /// The server completes from the `text` the editor holds, which may differ from the file on disk,
  /// so the text is passed rather than read.
  ///
  /// @param file the file being edited, relative to the site root
  /// @param text the file's full current text
  /// @param offset the caret position as a 0-based character offset into `text`
  Completions complete(Path file, String text, int offset);

  /// Starts the server again after it stopped, and leaves it ready.
  void restart();
}
