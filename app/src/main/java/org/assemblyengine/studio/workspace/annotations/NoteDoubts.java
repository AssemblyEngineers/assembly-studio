package org.assemblyengine.studio.workspace.annotations;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.proposal.Annotation;
import org.assemblyengine.studio.proposal.Annotations;
import org.jspecify.annotations.Nullable;

/// Local evidence of a doubtful association. A marker belongs to one world and one incarnation of a
/// link. Relinking changes the identity, so undo can recover the original doubt without changing
/// the copied annotations. Only the panel's file worker touches disk.
final class NoteDoubts {
  private final @Nullable Path folder;
  private final @Nullable Path root;
  private final String scope;
  private final Set<String> remembered = new HashSet<>();

  NoteDoubts(@Nullable WorldFormat world, @Nullable Path state) {
    root = world == null ? null : world.root();
    scope =
        world == null
            ? ""
            : world.root() + "\n" + world.assembly() + "\n" + world.declarationFingerprint();
    folder =
        world == null || state == null || state.startsWith(world.root())
            ? null
            : state.resolve("annotation-doubts");
  }

  private String key(Annotation note, Annotations.Link link) {
    var identity =
        Json.encode(
            List.of(
                scope,
                note.id(),
                note.created().toString(),
                note.proposal().toString(),
                note.element().toString(),
                note.file().toString(),
                note.memberAddress().toString(),
                link.kind().toString(),
                link.revision().toString()));
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256")
                  .digest(identity.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException impossible) {
      throw new AssertionError(impossible);
    }
  }

  Set<String> read(Annotations.Notes notes) {
    var ids = new HashSet<String>();
    for (var note : notes.annotations()) {
      if (note.element().isEmpty()) continue;
      var key = key(note, notes.link(note.id()));
      if (remembered.contains(key) || exists(key)) ids.add(note.id());
    }
    return ids;
  }

  private boolean exists(String key) {
    if (folder == null) return false;
    var file = folder.resolve(key);
    try {
      return Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
          && outsideWorld()
          && Files.size(file) == 0;
    } catch (IOException unavailable) {
      return false;
    }
  }

  // The preferences directory may itself be reached through a link. Check the closest
  // existing ancestor before creating anything, even when the state directory is absent.
  private boolean outsideWorld() throws IOException {
    if (folder == null || root == null) return false;
    for (var parent = folder; parent != null; parent = parent.getParent()) {
      if (Files.notExists(parent, LinkOption.NOFOLLOW_LINKS)) continue;
      return !parent.toRealPath().resolve(parent.relativize(folder)).startsWith(root);
    }
    return false;
  }

  void remember(Annotation note, Annotations.Link link) {
    var key = key(note, link);
    if (!remembered.add(key) || folder == null) return;
    try {
      if (!outsideWorld()) return;
      Files.createDirectories(folder);
      if (outsideWorld()) Files.createFile(folder.resolve(key));
    } catch (IOException unavailable) {
      // Optional memory. The current window still holds the observation.
    }
  }
}
