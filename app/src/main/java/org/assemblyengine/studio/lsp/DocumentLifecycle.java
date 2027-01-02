package org.assemblyengine.studio.lsp;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.jspecify.annotations.Nullable;

/// Owns buffers and findings for normalized, site-relative paths. The server lock serializes all
/// access except reads of the immutable finding view. A path's last issued version outlives its
/// buffers so a compile can name each version unambiguously, even across a close or restart.
final class DocumentLifecycle {
  private static final int KEPT_EDITS = 512;

  record Buffer(String text, int version) {}

  record FindingView(
      List<Diagnostic> findings, List<Diagnostic> outcomes, boolean holdingBackErrors) {}

  /// The buffers observed before parsing. A disk publication has no compiled overlay.
  record Publication(Path file, @Nullable Buffer open, @Nullable Buffer compiled, int lastVersion) {
    boolean diskBacked() {
      return compiled == null;
    }
  }

  private static final class Document {
    final int openedAt;
    final Deque<Edit> edits = new ArrayDeque<>();
    Buffer buffer;

    Document(Buffer buffer) {
      this.buffer = buffer;
      this.openedAt = buffer.version();
    }

    void change(Buffer next) {
      edits.addLast(Edit.between(buffer.version(), buffer.text(), next.version(), next.text()));
      if (edits.size() > KEPT_EDITS) edits.removeFirst();
      buffer = next;
    }
  }

  private static final class FileFindings {
    List<Diagnostic> entries;
    private @Nullable List<Diagnostic> pending;
    final @Nullable Buffer source;
    final int issuedWhenPublished;
    boolean awaitingStatus;

    FileFindings(List<Diagnostic> entries, @Nullable Buffer source, int issuedWhenPublished) {
      this.entries = List.copyOf(entries);
      if (entries.stream().anyMatch(d -> !d.related().isEmpty())) {
        pending = this.entries;
        this.entries = withoutLinks(entries, null);
      }
      this.source = source;
      this.issuedWhenPublished = issuedWhenPublished;
    }

    /// Keep the labels while waiting, but never expose a speculative buffer or destination.
    private static List<Diagnostic> withoutLinks(List<Diagnostic> findings, @Nullable Path file) {
      return findings.stream()
          .map(d -> {
            if (d.related().isEmpty()) return d;
            return d.withRelated(
                d.related().stream()
                    .map(place ->
                        file == null || file.equals(place.file()) ? place.unconfirmed() : place)
                    .toList());
          })
          .toList();
    }

    void settleLinks(boolean matched) {
      if (matched && pending != null) entries = pending;
      pending = null;
    }

    void forgetLinks(Path file) {
      if (entries.stream()
          .noneMatch(d -> d.related().stream().anyMatch(p -> p.file().equals(file)))) return;
      pending = null;
      entries = withoutLinks(entries, file);
    }

    boolean admitClear(@Nullable Integer version, @Nullable Document opened) {
      if (version == null) {
        if (opened == null) return true;
        // A disk clear cannot settle a finding already published for the reopened text.
        if (source == null || source.version() < opened.openedAt) awaitingStatus = true;
        return false;
      }
      if (source != null) return version >= source.version();
      // A disk list may cross an overlay's entire lifetime. A version issued after the list
      // arrived proves the overlay was checked later. Otherwise the next check must settle it.
      if (version > issuedWhenPublished) return true;
      awaitingStatus = true;
      return false;
    }
  }

  private final Map<Path, Integer> lastVersions = new HashMap<>();
  private final Map<Path, Document> open = new LinkedHashMap<>();
  private final Map<Path, Document> closing = new HashMap<>();
  private final Map<Path, FileFindings> findings = new LinkedHashMap<>();
  private volatile FindingView view = new FindingView(List.of(), List.of(), false);

  Buffer open(Path file, String text) {
    if (open.containsKey(file)) throw new IllegalStateException("Already open");
    var buffer = issue(file, text);
    closing.remove(file);
    open.put(file, new Document(buffer));
    // A disk link can still finish its point-only jump as this tab opens.
    updateFindingView();
    return buffer;
  }

  Buffer change(Path file, String text) {
    var document = Objects.requireNonNull(open.get(file), "Document not open");
    document.change(issue(file, text));
    forgetLinks(file);
    updateFindingView();
    return document.buffer;
  }

  boolean close(Path file) {
    var document = open.remove(file);
    if (document == null) return false;
    forgetLinks(file);
    // Keep the last overlay while its check can still replace an outstanding list or settle
    // findings that were typed over.
    if (findings.containsKey(file)) closing.put(file, document);
    updateFindingView();
    return true;
  }

  @Nullable Buffer buffer(Path file) {
    return buffer(open.get(file));
  }

  Map<Path, Buffer> openBuffers() {
    var snapshots = new LinkedHashMap<Path, Buffer>();
    open.forEach((file, document) -> snapshots.put(file, document.buffer));
    return snapshots;
  }

  /// The same text under a version the server has not seen, to send a document again.
  Buffer reissue(Path file) {
    var document = Objects.requireNonNull(open.get(file), "Document not open");
    document.buffer = issue(file, document.buffer.text());
    return document.buffer;
  }

  Map<Path, Buffer> resync() {
    // The replacement advances the wire version without introducing an edit to the text.
    open.forEach((file, document) -> document.buffer = issue(file, document.buffer.text()));
    return openBuffers();
  }

  Map<String, Integer> versions() {
    var versions = new LinkedHashMap<String, Integer>();
    open.forEach(
        (file, document) -> versions.put(SitePath.slashed(file), document.buffer.version()));
    return Map.copyOf(versions);
  }

  private int lastVersion(Path file) {
    return lastVersions.getOrDefault(file, 0);
  }

  private Buffer issue(Path file, String text) {
    int version = Math.incrementExact(lastVersion(file));
    lastVersions.put(file, version);
    return new Buffer(text, version);
  }

  void inheritFindings() {
    findings
        .values()
        .forEach(published -> {
          published.awaitingStatus = true;
          published.pending = null;
          published.entries = FileFindings.withoutLinks(published.entries, null);
        });
    updateFindingView();
  }

  void settleLinks(boolean matched) {
    for (var published : findings.values()) published.settleLinks(matched);
    updateFindingView();
  }

  private void forgetLinks(Path file) {
    for (var published : findings.values()) published.forgetLinks(file);
  }

  /// Status follows the compile's diagnostics. The caller has verified the text and inputs. Silence
  /// can settle an inherited list or an uncertain order between disk and overlay frames.
  void retireFindingsAwaitingStatus() {
    boolean retired =
        findings
            .entrySet()
            .removeIf(entry -> {
              if (!entry.getValue().awaitingStatus) return false;
              closing.remove(entry.getKey());
              return true;
            });
    if (retired) updateFindingView();
  }

  /// The engine may send this clear only once. Admit it and replace the findings before a tab can
  /// close or reopen, so a change in buffer identity cannot discard an accepted clear.
  boolean clearFindings(Path file, @Nullable Integer version) {
    if (version != null && (version <= 0 || version > lastVersion(file))) return false;
    var opened = open.get(file);
    var previous = findings.get(file);
    if (previous == null) return version == null ? opened == null : opened != null;
    if (!previous.admitClear(version, opened)) return false;
    findings.remove(file);
    closing.remove(file);
    updateFindingView();
    return true;
  }

  @Nullable Publication beginPublication(Path file, @Nullable Integer version) {
    // Even a dropped nonempty list means the engine now owes a clearing list. A subsequent
    // status cannot retire the existing findings by omission.
    var previous = findings.get(file);
    if (previous != null) previous.awaitingStatus = false;
    var opened = buffer(file);
    if (version == null)
      return opened == null ? new Publication(file, null, null, lastVersion(file)) : null;
    var compiled = opened != null ? opened : buffer(closing.get(file));
    if (compiled == null || version != compiled.version()) return null;
    return new Publication(file, opened, compiled, lastVersion(file));
  }

  boolean finishPublication(Publication publication, List<Diagnostic> entries) {
    return finishPublication(publication, entries, true);
  }

  boolean finishPublication(
      Publication publication, List<Diagnostic> entries, boolean stableBuffers) {
    var file = publication.file();
    // Parsing can outlast another open, edit or close. The version also catches an open and
    // close during parsing when there was no open buffer at either end.
    if (lastVersion(file) != publication.lastVersion() || buffer(file) != publication.open())
      return false;
    if (publication.open() == null
        && !publication.diskBacked()
        && buffer(closing.get(file)) != publication.compiled()) return false;
    var published = new FileFindings(entries, publication.compiled(), lastVersion(file));
    if (!stableBuffers) published.settleLinks(false);
    findings.put(file, published);
    // A disk list needs no old text or edits. The issued versions still identify a later clear.
    if (publication.diskBacked()) closing.remove(file);
    updateFindingView();
    return true;
  }

  private static @Nullable Buffer buffer(@Nullable Document document) {
    return document == null ? null : document.buffer;
  }

  FindingView findingView() {
    return view;
  }

  /// Until the next compile, keep findings outside edited text and hold those overwritten.
  private void updateFindingView() {
    var current = new ArrayList<Diagnostic>();
    var outcomes = new ArrayList<Diagnostic>();
    boolean heldBack = false;
    for (var entry : findings.entrySet()) {
      var published = entry.getValue();
      var source = published.source;
      var ranges = changedRanges(entry.getKey(), source);
      for (var finding : published.entries) {
        if (finding.outcome()) outcomes.add(finding);
        // There are ranges only for findings published with a source.
        else if (ranges == null
            || !typedOver(finding, Objects.requireNonNull(source).text(), ranges))
          current.add(finding);
        else heldBack |= finding.error() && !SolveStanding.inKit(finding);
      }
    }
    var next = new FindingView(List.copyOf(current), List.copyOf(outcomes), heldBack);
    if (!next.equals(view)) view = next;
  }

  private @Nullable List<TextSpan> changedRanges(Path file, @Nullable Buffer source) {
    if (source == null) return null;
    var document = open.getOrDefault(file, closing.get(file));
    if (document == null || document.buffer.version() == source.version()) return null;
    var now = document.buffer;
    var ranges = touched(document.edits, source.version(), now.version(), source.text().length());
    return ranges == null ? List.of(TextSpan.changedBetween(source.text(), now.text())) : ranges;
  }

  record TextSpan(int start, int end) {
    static TextSpan changedBetween(String before, String after) {
      int shorter = Math.min(before.length(), after.length());
      int prefix = 0;
      while (prefix < shorter && before.charAt(prefix) == after.charAt(prefix)) prefix++;
      int suffix = 0;
      while (suffix < shorter - prefix
          && before.charAt(before.length() - 1 - suffix)
              == after.charAt(after.length() - 1 - suffix)) suffix++;
      return new TextSpan(prefix, before.length() - suffix);
    }
  }

  /// One edit, measured in the text of its starting version.
  record Edit(int from, int to, TextSpan replaced, int length) {
    static Edit between(int from, String before, int to, String after) {
      var span = TextSpan.changedBetween(before, after);
      int unchangedLength = before.length() - (span.end() - span.start());
      int length = after.length() - unchangedLength;
      return new Edit(from, to, span, length);
    }
  }

  private record UnchangedText(int start, int original, int length) {
    int end() {
      return start + length;
    }
  }

  /// Maps each edit to its own range in the original text. Returns null when the retained edits
  /// cannot connect the two versions, for example after a resync or after trimming older edits.
  static @Nullable List<TextSpan> touched(
      Collection<Edit> history, int from, int to, int originalLength) {
    // Keep a position past the text so an edit at the end still maps after a full replacement.
    List<UnchangedText> kept = List.of(new UnchangedText(0, 0, originalLength + 1));
    var places = new ArrayList<TextSpan>();
    int version = from;
    for (var edit : history) {
      if (edit.to() <= from) continue;
      if (edit.from() != version) return null;
      var replaced = edit.replaced();
      int a = originalOffset(kept, replaced.start());
      int b = originalOffset(kept, replaced.end());
      places.add(new TextSpan(Math.min(a, b), Math.max(a, b)));
      kept = remainingText(kept, edit);
      version = edit.to();
      if (version == to) return places;
    }
    return version == to ? places : null;
  }

  private static List<UnchangedText> remainingText(List<UnchangedText> kept, Edit edit) {
    var replaced = edit.replaced();
    int shift = edit.length() - (replaced.end() - replaced.start());
    var remaining = new ArrayList<UnchangedText>();
    for (var part : kept) {
      if (part.start() < replaced.start()) {
        int length = Math.min(part.end(), replaced.start()) - part.start();
        if (length > 0) remaining.add(new UnchangedText(part.start(), part.original(), length));
      }
      if (part.end() > replaced.end()) {
        int cut = Math.max(part.start(), replaced.end());
        remaining.add(
            new UnchangedText(cut + shift, part.original() + cut - part.start(), part.end() - cut));
      }
    }
    return remaining;
  }

  /// A position inside new text maps to the next original position that survived the edits.
  private static int originalOffset(List<UnchangedText> kept, int place) {
    for (var part : kept) {
      if (part.start() > place) return part.original();
      if (place <= part.end()) return part.original() + place - part.start();
    }
    return kept.isEmpty() ? 0 : kept.getLast().original() + kept.getLast().length();
  }

  private static boolean typedOver(Diagnostic finding, String before, List<TextSpan> ranges) {
    if (!finding.positioned()) return false;
    if (finding.evidence().source() != null) return true;
    int start = finding.primaryRange().offsetIn(before);
    if (start < 0) return false;
    int end = finding.primaryRange().endOffsetIn(before);
    for (var range : ranges) if (start <= range.end() && end >= range.start()) return true;
    return false;
  }
}
