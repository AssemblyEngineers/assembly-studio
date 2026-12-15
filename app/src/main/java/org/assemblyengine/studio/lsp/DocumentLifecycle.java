package org.assemblyengine.studio.lsp;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;

/// Owns buffers and findings for normalized, site-relative paths. The server lock serializes all
/// access except reads of the immutable finding view. A path's last issued version outlives its
/// buffers so a compile can name each version unambiguously, even across a close or restart.
final class DocumentLifecycle {
  private static final int KEPT_EDITS = 512;

  record Buffer(String text, int version) {}

  record FindingView(
      List<Diagnostic> findings, List<Diagnostic> outcomes, boolean holdingBackErrors) {}

  /// The buffers observed before parsing, with the last issued version even when neither is open.
  record Publication(Path file, Integer version, Buffer open, Buffer compiled, int lastVersion) {
    Buffer checkedBuffer() {
      return version != null && compiled != null && version == compiled.version() ? compiled : null;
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

  private record FileFindings(List<Diagnostic> entries, Buffer source) {}

  private final Map<Path, Integer> lastVersions = new HashMap<>();
  private final Map<Path, Document> open = new LinkedHashMap<>();
  private final Map<Path, Document> closing = new HashMap<>();
  private final Map<Path, FileFindings> findings = new LinkedHashMap<>();
  private final Set<Path> inherited = new HashSet<>();
  private volatile FindingView view = new FindingView(List.of(), List.of(), false);

  Buffer open(Path file, String text) {
    if (open.containsKey(file)) throw new IllegalStateException("Already open");
    var buffer = issue(file, text);
    closing.remove(file);
    open.put(file, new Document(buffer));
    updateFindingView();
    return buffer;
  }

  Buffer change(Path file, String text) {
    var document = Objects.requireNonNull(open.get(file), "Document not open");
    document.change(issue(file, text));
    updateFindingView();
    return document.buffer;
  }

  boolean close(Path file) {
    var document = open.remove(file);
    if (document == null) return false;
    // Keep the last text and edits so that a finding typed over stays held while the engine
    // checks the last open text or the saved file.
    var previous = findings.get(file);
    if (previous != null && previous.source() != null) closing.put(file, document);
    updateFindingView();
    return true;
  }

  Buffer buffer(Path file) {
    return buffer(open.get(file));
  }

  Map<Path, Buffer> openBuffers() {
    var snapshots = new LinkedHashMap<Path, Buffer>();
    open.forEach((file, document) -> snapshots.put(file, document.buffer));
    return snapshots;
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
    inherited.addAll(findings.keySet());
  }

  boolean hasInheritedFindings() {
    return !inherited.isEmpty();
  }

  /// Status follows the compile's diagnostics. Once it covers the current text and inputs, any file
  /// the new process has yet to publish, including a closed file, came back clean.
  void retireInheritedFindings() {
    for (var file : inherited) {
      findings.remove(file);
      closing.remove(file);
    }
    inherited.clear();
    updateFindingView();
  }

  /// The engine may send this clear only once. Admit it and replace the findings before a tab can
  /// close or reopen, so a change in buffer identity cannot discard an accepted clear.
  boolean clearFindings(Path file, Integer version) {
    var publication = admittedPublication(file, version, true);
    if (publication == null) return false;
    replaceFindings(publication, List.of());
    return true;
  }

  Publication beginPublication(Path file, Integer version) {
    return admittedPublication(file, version, false);
  }

  private Publication admittedPublication(Path file, Integer version, boolean empty) {
    var opened = open.get(file);
    // Versioned findings can still name the last overlay of a recently closed file.
    var compiled = opened != null || version == null ? opened : closing.get(file);
    // Even a dropped list means the engine now owes a clearing list. Its status cannot use
    // silence to retire findings inherited for this path.
    inherited.remove(file);
    if (!accepts(file, compiled, version, empty)) return null;
    return new Publication(file, version, buffer(opened), buffer(compiled), lastVersion(file));
  }

  private boolean accepts(Path file, Document document, Integer version, boolean empty) {
    if (document == null) return version == null;
    if (version == null || version > document.buffer.version()) return false;
    if (version == document.buffer.version()) return true;
    if (!empty) return false;
    // The engine sends an empty list only once. It can retire earlier findings, but a clearing
    // list from before this open cannot retire findings already published for this open.
    var previous = findings.get(file);
    return version >= document.openedAt
        || previous == null
        || previous.source() == null
        || previous.source().version() < document.openedAt;
  }

  boolean finishPublication(Publication publication, List<Diagnostic> entries) {
    var file = publication.file();
    // Parsing can outlast another open, edit or close. The version also catches an open and
    // close during parsing when there was no open buffer at either end.
    if (lastVersion(file) != publication.lastVersion() || buffer(file) != publication.open())
      return false;
    if (publication.open() == null
        && publication.version() != null
        && buffer(closing.get(file)) != publication.compiled()) return false;
    replaceFindings(publication, entries);
    return true;
  }

  private void replaceFindings(Publication publication, List<Diagnostic> entries) {
    var file = publication.file();
    var checked = publication.checkedBuffer();
    findings.put(file, new FileFindings(List.copyOf(entries), checked));
    // A closed file now has findings for its last open text or its saved text.
    if (publication.open() == null && (checked != null || publication.version() == null))
      closing.remove(file);
    updateFindingView();
  }

  private static Buffer buffer(Document document) {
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
      var source = published.source();
      var ranges = changedRanges(entry.getKey(), source);
      for (var finding : published.entries()) {
        if (finding.outcome()) outcomes.add(finding);
        else if (ranges == null || !typedOver(finding, source.text(), ranges)) current.add(finding);
        else heldBack |= finding.error();
      }
    }
    var next = new FindingView(List.copyOf(current), List.copyOf(outcomes), heldBack);
    if (!next.equals(view)) view = next;
  }

  private List<TextSpan> changedRanges(Path file, Buffer source) {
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
  static List<TextSpan> touched(Collection<Edit> history, int from, int to, int originalLength) {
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
    int start = Diagnostic.sourceOffset(before, finding.line(), finding.start(), finding.end());
    if (start < 0) return false;
    int end = start + finding.end() - finding.start();
    for (var range : ranges) if (start <= range.end() && end >= range.start()) return true;
    return false;
  }
}
