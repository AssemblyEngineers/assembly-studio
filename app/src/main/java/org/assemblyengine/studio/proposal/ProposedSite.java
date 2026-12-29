package org.assemblyengine.studio.proposal;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.proposal.SolverAcceptance.Buffer;
import org.assemblyengine.studio.proposal.SolverAcceptance.Check;
import org.assemblyengine.studio.proposal.SolverAcceptance.Told;
import org.jspecify.annotations.Nullable;

/// The design files and new files of a site as the offers of one transaction leave them. Offers are
/// applied in solve order, and each is checked against the text the earlier ones leave. Nothing is
/// written.
final class ProposedSite {
  private static final int MAX_DESIGN = 67_108_864;

  private record Text(byte @Nullable [] original, byte @Nullable [] proposed) {}

  private final StoreDisk disk;
  private final Map<Path, Text> designs = new LinkedHashMap<>();
  // New files and their folders, by the name a case-insensitive volume knows them by.
  private final Map<String, String> files = new HashMap<>();
  private final Map<String, String> folders = new HashMap<>();

  ProposedSite(StoreDisk disk) {
    this.disk = disk;
  }

  /// Checks every guard of one offer, then applies its design edits.
  void apply(SolverOffer offer, SolverAcceptance.Host host) throws IOException {
    var again = offer.solved().isEmpty() ? "run the survey again" : "solve again";
    if (offer.design() != null) checkSolved(offer, host, again);
    for (var file : offer.data()) claim(file.to(), host, again);
    for (var edit : offer.edits()) applyEdit(edit, host, again);
    for (var file : offer.destinations()) requireWritable(file, again);
  }

  /// A folder Studio may not write to would stop the save part way, with no reason to give.
  private void requireWritable(Path file, String again) throws IOException {
    var folder = disk.unwritableFolder(file);
    if (folder == null) return;
    throw told(
        "Studio isn’t allowed to write to "
            + (folder.equals(StoreDisk.ROOT) ? "the site folder" : SitePath.slashed(folder))
            + ". No files changed. Allow writing to it, then "
            + again
            + ".");
  }

  /// Applies one offer's design edits as [#apply] would, without its guards, and gives the text
  /// each file had and would have.
  List<SolverAcceptance.DesignText> show(SolverOffer offer) throws IOException {
    var shown = new ArrayList<SolverAcceptance.DesignText>();
    for (var edit : offer.edits()) shown.add(show(edit));
    return shown;
  }

  private SolverAcceptance.DesignText show(SolverOffer.DesignEdit edit) throws IOException {
    var path = edit.file();
    var held = designs.get(path);
    if (held == null) {
      var saved = disk.stat(path) == null ? null : disk.read(path, MAX_DESIGN);
      held = remember(path, saved);
    }
    var bytes = held.proposed();
    boolean fits =
        edit.creates()
            ? bytes == null
            : bytes != null && StoreDisk.hash(bytes).equals(edit.fingerprint());
    if (!fits) return new SolverAcceptance.DesignText(path, null, null, edit.fingerprint());
    var name = SitePath.slashed(path);
    String before;
    String after;
    try {
      before = bytes == null ? null : decoded(name, bytes);
      after = WorkspaceEditApplier.proposedText(path, before == null ? "" : before, edit.edits());
    } catch (IOException unreadable) {
      return new SolverAcceptance.DesignText(path, null, null);
    }
    designs.put(path, new Text(held.original(), after.getBytes(UTF_8)));
    return new SolverAcceptance.DesignText(path, before, after);
  }

  /// The design files the offers change, in the order they were first named.
  List<Path> changed() {
    var changed = new ArrayList<Path>();
    designs.forEach((path, text) -> {
      if (text.proposed() != text.original()) changed.add(path);
    });
    return changed;
  }

  /// The text on disk now, or null for a file the offers create.
  byte @Nullable [] original(Path path) {
    return Objects.requireNonNull(designs.get(path)).original();
  }

  /// The text to write at `path`, one of the files [#changed] names.
  byte[] proposed(Path path) {
    return Objects.requireNonNull(Objects.requireNonNull(designs.get(path)).proposed());
  }

  private void checkSolved(SolverOffer offer, SolverAcceptance.Host host, String again)
      throws IOException {
    var path = Objects.requireNonNull(offer.design());
    var buffer = buffer(host, path, again);
    Check.VERSION_MODIFIED.require(
        buffer == null
            ? offer.version() == null
            : offer.version() == null && host.solvedSavedFiles()
                || buffer.version() != null && buffer.version().equals(offer.version()));
    var text =
        Check.DESIGN_MODIFIED.reading(
            path,
            false,
            () -> {
              var held = designs.get(path);
              return held != null ? held : remember(path, disk.read(path, MAX_DESIGN));
            });
    Check.DESIGN_MODIFIED.require(
        text.proposed() != null
            && StoreDisk.hash(text.proposed()).equals(offer.designFingerprint()));
    Check.BUFFER_MODIFIED.require(buffer == null || holds(buffer, text.original()));
  }

  private void applyEdit(SolverOffer.DesignEdit edit, SolverAcceptance.Host host, String again)
      throws IOException {
    var path = edit.file();
    var name = SitePath.slashed(path);
    var held = designs.get(path);
    if (edit.creates()) {
      if (held != null) throw told("The results create " + name + " twice. No files changed.");
      claim(path, host, again);
      held = remember(path, null);
    } else {
      if (held == null)
        held =
            remember(
                path,
                Check.DESIGN_MODIFIED.reading(path, false, () -> disk.read(path, MAX_DESIGN)));
      requireSameName(path, again);
      guard(edit, held, buffer(host, path, again), again);
    }
    var before = held.proposed() == null ? "" : decoded(name, held.proposed());
    String after;
    try {
      after = WorkspaceEditApplier.proposedText(path, before, edit.edits());
    } catch (IOException doesNotFit) {
      throw told("The result’s edits don’t fit " + name + ". Studio changed no files.");
    }
    designs.put(path, new Text(held.original(), after.getBytes(UTF_8)));
  }

  /// A disk that ignores case, or how a letter is composed, finds a renamed file under its old
  /// name. An edit written there could not be undone, since the checkpoint holds the new name.
  private void requireSameName(Path path, String again) throws IOException {
    Path folder = StoreDisk.ROOT;
    for (var part : path) {
      var wanted = part.toString();
      var found = entry(folder, wanted);
      if (found == null) return;
      folder = folder.resolve(found);
      if (found.equals(wanted)) continue;
      var alike =
          Normalizer.normalize(found, Normalizer.Form.NFC)
              .equals(Normalizer.normalize(wanted, Normalizer.Form.NFC));
      throw told(
          "The result edits "
              + SitePath.slashed(path)
              + ", but the disk now has "
              + SitePath.slashed(folder)
              + (alike ? ", which spells a letter another way. " : ". ")
              + "Rename it back, then "
              + again
              + ".");
    }
  }

  /// A tab whose text is saved must still be at the version the result was made for. One with
  /// unsaved text is treated as an agent's edit treats it: the file is written, the tab keeps its
  /// text and offers both.
  private static void guard(
      SolverOffer.DesignEdit edit, Text held, @Nullable Buffer buffer, String again)
      throws IOException {
    var name = SitePath.slashed(edit.file());
    if (held.proposed() == null || !StoreDisk.hash(held.proposed()).equals(edit.fingerprint())) {
      if (buffer != null
          && StoreDisk.hash(buffer.text().getBytes(UTF_8)).equals(edit.fingerprint()))
        throw told(
            name + " has unsaved text that the result was made from. Save it, then " + again + ".");
      throw told(
          name
              + " changed since the result was made, so its edit no longer fits. "
              + capitalized(again)
              + ".");
    }
    if (buffer != null && !holds(buffer, held.original())) return;
    // A tab opened since a result that had no open file to give a version of holds the same
    // text, or the check above would have left it alone.
    boolean moved =
        buffer == null
            ? edit.version() != null
            : edit.version() != null && !edit.version().equals(buffer.version());
    if (moved)
      throw told(
          name
              + " was opened, closed or edited after the result was made. "
              + capitalized(again)
              + ".");
  }

  /// A new file never replaces one, also when only the case or the composition of a name differs,
  /// and a document that is open counts as a file.
  private void claim(Path path, SolverAcceptance.Host host, String again) throws IOException {
    var name = SitePath.slashed(path);
    Path folder = StoreDisk.ROOT;
    for (int i = 0; i < path.getNameCount(); i++) {
      var wanted = path.getName(i).toString();
      var found = entry(folder, wanted);
      if (found == null) break;
      var here = folder.resolve(found);
      var shown = SitePath.slashed(here);
      boolean last = i == path.getNameCount() - 1;
      if (last)
        throw told(
            shown
                + " already exists, so "
                + name
                + " can’t be created. Move or rename "
                + shown
                + ", then "
                + again
                + ".");
      BasicFileAttributes attributes;
      try {
        attributes = disk.stat(here);
      } catch (IOException linked) {
        throw told(
            shown
                + " is a link or can’t be read, so "
                + name
                + " can’t be created. No files changed. Put a folder there, then "
                + again
                + ".");
      }
      if (!found.equals(wanted) || attributes == null || !attributes.isDirectory())
        throw told(
            shown + " is in the way of " + name + ". Move or rename it, then " + again + ".");
      folder = here;
    }
    if (buffer(host, path, again) != null)
      throw told(
          name
              + " is open and not saved yet, so it can’t be created. Close it, then "
              + again
              + ".");
    reserve(path);
  }

  private void reserve(Path path) throws IOException {
    var name = SitePath.slashed(path);
    Path prefix = StoreDisk.ROOT;
    for (int i = 0; i < path.getNameCount(); i++) {
      prefix = prefix.resolve(path.getName(i));
      var spelled = SitePath.slashed(prefix);
      var key = folded(spelled);
      boolean last = i == path.getNameCount() - 1;
      var clash = files.get(key);
      var folder = folders.get(key);
      if (clash != null || folder != null && (last || !folder.equals(spelled)))
        throw told(
            "The results create two files that can’t both exist, one of them "
                + name
                + ". No files changed.");
      (last ? files : folders).put(key, spelled);
    }
  }

  private @Nullable String entry(Path folder, String wanted) throws IOException {
    var key = folded(wanted);
    String found = null;
    try (var entries = disk.directory(folder)) {
      for (var child : entries) {
        var name = child.getFileName().toString();
        if (name.equals(wanted)) return name;
        if (folded(name).equals(key)) found = name;
      }
    }
    return found;
  }

  private static String folded(String name) {
    return Normalizer.normalize(name, Normalizer.Form.NFC)
        .toUpperCase(Locale.ROOT)
        .toLowerCase(Locale.ROOT);
  }

  private Text remember(Path path, byte @Nullable [] bytes) {
    var text = new Text(bytes, bytes);
    designs.put(path, text);
    return text;
  }

  private static @Nullable Buffer buffer(SolverAcceptance.Host host, Path path, String again)
      throws IOException {
    try {
      return Check.BUFFER_MODIFIED.reading(path, false, () -> host.buffer(path));
    } catch (IllegalStateException unchecked) {
      // An open tab whose text the engine hasn't checked has no version to compare.
      throw told(
          unchecked.getMessage() + " No files changed. " + capitalized(again) + " once it has.");
    }
  }

  private static boolean holds(Buffer buffer, byte @Nullable [] saved) {
    return saved != null
        && StoreDisk.hash(buffer.text().getBytes(UTF_8)).equals(StoreDisk.hash(saved));
  }

  static String decoded(String name, byte[] bytes) throws IOException {
    try {
      return UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
    } catch (CharacterCodingException notText) {
      throw told(name + " isn’t readable text, so Studio changed no files.");
    }
  }

  private static String capitalized(String text) {
    return Character.toUpperCase(text.charAt(0)) + text.substring(1);
  }

  private static SolverAcceptance.Refusal told(String sentence) {
    return new SolverAcceptance.Refusal(Check.CONFLICT, new Told(sentence));
  }
}
