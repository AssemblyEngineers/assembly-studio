package org.assemblyengine.studio.proposal;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import org.assemblyengine.studio.artifacts.SiteWriteLock;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.checkpoint.SiteFiles;
import org.assemblyengine.studio.contracts.DesignFiles;
import org.assemblyengine.studio.contracts.DurableFiles;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.jspecify.annotations.Nullable;

/// Shared working notes for a legacy site or one inspected assembly.
///
/// Read and merge edits off the event dispatch thread so concurrent saves can be retried. The file
/// format is defined in `contracts/annotations.schema.json`.
public final class Annotations {
  private static final int ATTEMPTS = 5;
  private static final Pattern SNAPSHOT = Pattern.compile("sha256:[0-9a-f]{6,64}");
  // Studio's own fields. The contract allows additional properties, which other readers ignore.
  private static final String LOST = "studioAssociationLost";
  private static final String UNCERTAIN = "studioAssociationUncertain";
  private static final String PHYSICAL = "studioWorldFile";
  private static final String REVISION = "studioLinkRevision";
  private static final String KIND = "studioElementKind";

  private final SiteWriteLock layout;
  private final Path relative;

  public Annotations(Path site, @Nullable WorldFormat world) {
    layout = new SiteWriteLock(site, world);
    relative =
        world == null
            ? Path.of(".ae", "studio", "annotations.json")
            : Path.of(".ae-world", "studio", world.assembly(), "studio", "annotations.json");
  }

  public Path file() {
    return layout.root().resolve(relative);
  }

  private static Annotations legacy(Path site) {
    return new Annotations(site, null);
  }

  private static final BeforeMove NO_INTERLEAVING = () -> {};

  /// Where the annotations of `site` are kept, which need not exist yet.
  public static Path file(Path site) {
    return legacy(site).file();
  }

  /// What Studio recorded about a note's link beyond the published contract.
  ///
  /// @param kind the kind of the element the note was made on or last linked to, when Studio knew
  ///   it. The engine gives a declaration no identity that lasts between checks, so its kind is the
  ///   strongest evidence that a same-named element is the one the note was made on.
  /// @param uncertain whether Studio saw the noted element give way to another of the same name,
  ///   and the builder has not yet linked the note again
  public record Link(Optional<String> kind, boolean uncertain, Optional<String> revision) {
    public Link(Optional<String> kind, boolean uncertain) {
      this(kind, uncertain, Optional.empty());
    }

    static final Link NONE = new Link(Optional.empty(), false);
  }

  /// Validated notes with what Studio recorded about each link, by note ID.
  public record Notes(List<Annotation> annotations, Map<String, Link> links) {
    public Notes {
      annotations = List.copyOf(annotations);
      links = Map.copyOf(links);
    }

    public Link link(String id) {
      return links.getOrDefault(id, Link.NONE);
    }
  }

  /// Reads validated notes, or none if the annotations file does not exist.
  public static List<Annotation> read(Path site) throws IOException {
    return legacy(site).read();
  }

  public List<Annotation> read() throws IOException {
    return readNotes().annotations();
  }

  /// Reads validated notes and their recorded links, or none if the file does not exist.
  public static Notes readNotes(Path site) throws IOException {
    return legacy(site).readNotes();
  }

  public Notes readNotes() throws IOException {
    var disk = disk();
    return disk.bytes() == null ? new Notes(List.of(), Map.of()) : parseNotes(decode(disk.bytes()));
  }

  /// What Studio recorded about each note's link, by note ID.
  public static Map<String, Link> readLinks(Path site) throws IOException {
    return readNotes(site).links();
  }

  /// The same contract reader used for disk input and published examples.
  public static List<Annotation> parse(String text) throws IOException {
    return data(text).annotations();
  }

  public static Notes parseNotes(String text) throws IOException {
    var data = data(text);
    var links = new LinkedHashMap<String, Link>();
    try {
      for (var entry : data.entries().entrySet()) links.put(entry.getKey(), link(entry.getValue()));
    } catch (RuntimeException malformed) {
      throw new IOException("Invalid annotation", malformed);
    }
    return new Notes(data.annotations(), links);
  }

  private static Link link(Map<String, @Nullable Object> entry) {
    return new Link(
        optionalString(entry, KIND),
        Boolean.TRUE.equals(entry.get(UNCERTAIN)),
        optionalString(entry, REVISION));
  }

  private record Data(
      Map<String, @Nullable Object> root,
      LinkedHashMap<String, Map<String, @Nullable Object>> entries,
      List<Annotation> annotations) {}

  private static Data data(String text) throws IOException {
    try {
      var root = Json.object(Objects.requireNonNull(Json.parse(text)));
      require(longInteger(root.get("version")) == 1);
      require(!root.containsKey("format"));
      var entries = new LinkedHashMap<String, Map<String, @Nullable Object>>();
      var notes = new ArrayList<Annotation>();
      for (var value : Json.array(Objects.requireNonNull(root.get("annotations")))) {
        // A null entry has to reach annotation(), which says which part of the file is invalid.
        var entry = value == null ? null : Json.object(value);
        var annotation = annotation(entry);
        require(entries.putIfAbsent(annotation.id(), Objects.requireNonNull(entry)) == null);
        notes.add(annotation);
      }
      return new Data(root, entries, List.copyOf(notes));
    } catch (RuntimeException malformed) {
      throw new IOException("Invalid annotations file", malformed);
    }
  }

  private static Annotation annotation(@Nullable Map<String, @Nullable Object> row)
      throws IOException {
    try {
      var entry = Objects.requireNonNull(row);
      var id = string(entry.get("id"));
      var note = string(entry.get("note"));
      var status =
          switch (string(entry.get("status"))) {
            case "open" -> Annotation.Status.OPEN;
            case "done" -> Annotation.Status.DONE;
            default -> throw new IllegalArgumentException("Unknown annotation status");
          };
      var at =
          entry.containsKey("at")
              ? Optional.of(parsePosition(entry.get("at")))
              : Optional.<Annotation.Position>empty();
      var box =
          entry.containsKey("box")
              ? Optional.of(parseBox(entry.get("box")))
              : Optional.<Annotation.Box>empty();
      require(!(at.isPresent() && box.isPresent()));
      var snapshot = optionalString(entry, "snapshot");
      require(snapshot.isEmpty() || SNAPSHOT.matcher(snapshot.get()).matches());
      var created = optionalString(entry, "created").map(Instant::parse);
      var proposal = optionalPositiveLong(entry, "proposal");
      var element = optionalString(entry, "element");
      var file = optionalString(entry, "file");
      var line = optionalLine(entry, file);
      var memberAddress = optionalMemberAddress(entry, element);
      return new Annotation(
          id,
          created,
          proposal,
          at,
          box,
          snapshot,
          status,
          element,
          file,
          line,
          memberAddress,
          note,
          Boolean.TRUE.equals(entry.get(LOST)),
          Boolean.TRUE.equals(entry.get(PHYSICAL)));
    } catch (RuntimeException malformed) {
      throw new IOException("Invalid annotation", malformed);
    }
  }

  private static Annotation.Position parsePosition(@Nullable Object value) {
    var xyz = Json.array(Objects.requireNonNull(value));
    require(xyz.size() == 3);
    return new Annotation.Position(integer(xyz.get(0)), integer(xyz.get(1)), integer(xyz.get(2)));
  }

  private static Annotation.Box parseBox(@Nullable Object value) {
    var object = Json.object(Objects.requireNonNull(value));
    require(object.containsKey("min") && object.containsKey("max"));
    return new Annotation.Box(parsePosition(object.get("min")), parsePosition(object.get("max")));
  }

  private static Optional<Long> optionalPositiveLong(
      Map<String, @Nullable Object> entry, String key) {
    if (!entry.containsKey(key)) return Optional.empty();
    long value = longInteger(entry.get(key));
    require(value > 0);
    return Optional.of(value);
  }

  private static Optional<Integer> optionalLine(
      Map<String, @Nullable Object> entry, Optional<String> file) {
    if (!entry.containsKey("line")) return Optional.empty();
    int number = integer(entry.get("line"));
    require(number > 0 && file.isPresent());
    return Optional.of(number);
  }

  private static Optional<Annotation.MemberAddress> optionalMemberAddress(
      Map<String, @Nullable Object> entry, Optional<String> element) {
    if (!entry.containsKey("address")) return Optional.empty();
    var address = Json.object(Objects.requireNonNull(entry.get("address")));
    var member = string(address.get("member"));
    var row = address.containsKey("row") ? integer(address.get("row")) : -1;
    var field = optionalString(address, "field");
    require(element.isPresent() && (!address.containsKey("row") || row >= 0));
    return Optional.of(
        new Annotation.MemberAddress(
            new ShapeId(member, row, field.orElse(null)), string(address.get("label"))));
  }

  private static String string(@Nullable Object value) {
    var text = (String) value;
    require(text != null && !text.isEmpty());
    return Objects.requireNonNull(text);
  }

  private static Optional<String> optionalString(Map<String, @Nullable Object> entry, String key) {
    return entry.containsKey(key) ? Optional.of(string(entry.get(key))) : Optional.empty();
  }

  private static int integer(@Nullable Object value) {
    return Math.toIntExact(longInteger(value));
  }

  private static long longInteger(@Nullable Object value) {
    return value instanceof BigDecimal decimal
        ? decimal.longValueExact()
        : Objects.requireNonNull((Long) value);
  }

  private static void require(boolean valid) {
    if (!valid) throw new IllegalArgumentException("Annotation contract violation");
  }

  /// Appends a review comment. Its id is chosen again on each retry against the latest file.
  public static Annotation append(
      Path site,
      long checkpoint,
      Optional<String> element,
      Optional<String> file,
      Optional<Integer> line,
      String note)
      throws IOException {
    return legacy(site).append(checkpoint, element, file, line, note, NO_INTERLEAVING);
  }

  @FunctionalInterface
  interface BeforeMove {
    void run() throws IOException;
  }

  static Annotation append(
      Path site,
      long checkpoint,
      Optional<String> element,
      Optional<String> file,
      Optional<Integer> line,
      String note,
      BeforeMove beforeMove)
      throws IOException {
    return legacy(site).append(checkpoint, element, file, line, note, beforeMove);
  }

  public Annotation append(
      long checkpoint,
      Optional<String> element,
      Optional<String> file,
      Optional<Integer> line,
      String note)
      throws IOException {
    return append(checkpoint, element, file, line, note, NO_INTERLEAVING);
  }

  private Annotation append(
      long checkpoint,
      Optional<String> element,
      Optional<String> file,
      Optional<Integer> line,
      String note,
      BeforeMove beforeMove)
      throws IOException {
    var context = new LinkedHashMap<String, @Nullable Object>();
    context.put("proposal", checkpoint);
    if (layout.world() != null && element.isEmpty() && file.isPresent())
      context.put(PHYSICAL, true);
    element.ifPresent(value -> context.put("element", value));
    file.ifPresent(value -> context.put("file", value));
    line.ifPresent(value -> context.put("line", value.longValue()));
    return append(note, context, beforeMove).note();
  }

  /// Readers of annotations.json should treat studioWorldFile=true as a physical path from the
  /// world root. An unmarked file-only comment can also be a copied site-relative path. When both
  /// interpretations exist, the agent refuses the attachment. Other readers should preserve
  /// studioWorldFile and studioLinkRevision, the identity of an explicit relink. A converted note's
  /// local file belongs under the inspected assembly. A qualified note already names a physical
  /// design. Reject mixed spellings and paths outside the assembly.
  public static Optional<Path> worldDesign(WorldFormat world, Annotation note) {
    var name = note.element().orElse("");
    var file = note.file().orElse("");
    var assembly = Path.of(world.assembly());
    // The draft checks both possible spellings of unmarked, assembly-prefixed file-only notes
    // on its worker. A local element name identifies the old spelling without a disk lookup.
    boolean local =
        name.isEmpty() ? !file.startsWith(world.assembly() + "/") : name.matches("[a-z][a-z0-9_]*");
    if (world.converted() && local && !note.physicalFile()) {
      if (file.equals("assembly.ae")) file = Objects.requireNonNullElse(world.renamedDesign(), "");
      file = world.assembly() + "/" + file;
    } else if (!name.isEmpty() && !name.startsWith(world.assembly() + ".")) return Optional.empty();
    try {
      var path = Path.of(file);
      return SitePath.slashed(path).equals(file) && DesignFiles.acceptsElements(path, assembly)
          ? Optional.of(path)
          : Optional.empty();
    } catch (java.nio.file.InvalidPathException invalid) {
      return Optional.empty();
    }
  }

  /// The element a note is placed on.
  ///
  /// @param kind the element's kind, when Studio knows it, kept as evidence of which element it was
  public record Target(
      String element,
      Optional<String> file,
      Optional<Annotation.MemberAddress> part,
      Optional<String> kind) {
    public Target(String element, Optional<String> file, Optional<Annotation.MemberAddress> part) {
      this(element, file, part, Optional.empty());
    }

    public String label() {
      return part.map(address -> address.inElement(element)).orElse(element);
    }
  }

  private static Map<String, @Nullable Object> address(Annotation.MemberAddress part) {
    var address = new LinkedHashMap<String, @Nullable Object>();
    var shape = part.part();
    address.put("member", shape.member());
    if (shape.row() >= 0) address.put("row", (long) shape.row());
    if (shape.field() != null) address.put("field", shape.field());
    address.put("label", part.label());
    return address;
  }

  /// Appends an open spatial point note and returns its undo step.
  public static NoteChange appendAt(
      Path site, Annotation.Position at, String note, Optional<Target> target) throws IOException {
    return legacy(site).appendAt(at, note, target, NO_INTERLEAVING);
  }

  static NoteChange appendAt(
      Path site,
      Annotation.Position at,
      String note,
      Optional<Target> target,
      BeforeMove beforeMove)
      throws IOException {
    return legacy(site).appendAt(at, note, target, beforeMove);
  }

  public NoteChange appendAt(Annotation.Position at, String note, Optional<Target> target)
      throws IOException {
    return appendAt(at, note, target, NO_INTERLEAVING);
  }

  private NoteChange appendAt(
      Annotation.Position at, String note, Optional<Target> target, BeforeMove beforeMove)
      throws IOException {
    var context = new LinkedHashMap<String, @Nullable Object>();
    context.put("at", coordinates(at));
    putTarget(context, target);
    return append(note, context, beforeMove);
  }

  /// Appends an open spatial box note and returns its undo step.
  public static NoteChange appendBox(
      Path site, Annotation.Box box, String note, Optional<Target> target) throws IOException {
    return legacy(site).appendBox(box, note, target, NO_INTERLEAVING);
  }

  static NoteChange appendBox(
      Path site, Annotation.Box box, String note, Optional<Target> target, BeforeMove beforeMove)
      throws IOException {
    return legacy(site).appendBox(box, note, target, beforeMove);
  }

  public NoteChange appendBox(Annotation.Box box, String note, Optional<Target> target)
      throws IOException {
    return appendBox(box, note, target, NO_INTERLEAVING);
  }

  private NoteChange appendBox(
      Annotation.Box box, String note, Optional<Target> target, BeforeMove beforeMove)
      throws IOException {
    var context = new LinkedHashMap<String, @Nullable Object>();
    context.put("box", boxMap(box));
    putTarget(context, target);
    return append(note, context, beforeMove);
  }

  private static void putTarget(Map<String, @Nullable Object> context, Optional<Target> target) {
    target.ifPresent(place -> {
      context.put("element", place.element());
      place.file().ifPresent(file -> context.put("file", file));
      place.part().ifPresent(part -> context.put("address", address(part)));
      place.kind().ifPresent(kind -> context.put(KIND, kind));
    });
  }

  private static List<Long> coordinates(Annotation.Position at) {
    return List.of((long) at.x(), (long) at.y(), (long) at.z());
  }

  private static Map<String, @Nullable Object> boxMap(Annotation.Box box) {
    var map = new LinkedHashMap<String, @Nullable Object>();
    map.put("min", coordinates(box.min()));
    map.put("max", coordinates(box.max()));
    return map;
  }

  private NoteChange append(
      String note, Map<String, @Nullable Object> context, BeforeMove beforeMove)
      throws IOException {
    var created = Instant.now().toString();
    return update(
        current -> {
          long next = 1;
          while (current.entries().containsKey("a" + next)) next++;
          var entry = new LinkedHashMap<String, @Nullable Object>();
          entry.put("id", "a" + next);
          entry.put("created", created);
          entry.putAll(context);
          entry.put("note", note);
          entry.put("status", "open");
          var checked = annotation(entry);
          int index = current.entries().size();
          current.entries().put(checked.id(), entry);
          return new Change<>(new NoteChange(checked, index, null, entry, List.of()), true);
        },
        beforeMove);
  }

  /// Updates only the note fields the builder edited, keeping changes to other fields.
  public static NoteChange edit(
      Path site, Annotation original, Optional<Annotation.Position> at, String text)
      throws IOException {
    return edit(site, original, at, original.box(), text);
  }

  /// Updates only the note, point and box fields the builder edited, keeping other fields intact.
  public static NoteChange edit(
      Path site,
      Annotation original,
      Optional<Annotation.Position> at,
      Optional<Annotation.Box> box,
      String text)
      throws IOException {
    return legacy(site).edit(original, at, box, text);
  }

  public NoteChange edit(
      Annotation original,
      Optional<Annotation.Position> at,
      Optional<Annotation.Box> box,
      String text)
      throws IOException {
    if (at.isPresent() && box.isPresent()) {
      throw new IllegalArgumentException("Annotation cannot have both point and box");
    }
    return update(
        current -> {
          var entry = requireEntry(current, original.id());
          var latest = annotation(entry);
          checkIdentity(original, latest);
          var fields = new ArrayList<String>();
          var next = new LinkedHashMap<String, @Nullable Object>(entry);
          applyEditField(
              original.id(), original.note(), latest.note(), text, "note", text, next, fields);
          applyEditSpatial(original, latest, at, box, next, fields);
          return changeEntry(current, entry, next, fields);
        },
        NO_INTERLEAVING);
  }

  private static void applyEditSpatial(
      Annotation original,
      Annotation latest,
      Optional<Annotation.Position> at,
      Optional<Annotation.Box> box,
      Map<String, @Nullable Object> next,
      List<String> fields)
      throws IOException {
    if (!at.equals(original.at())) {
      if (!original.at().equals(latest.at())) throw changedNote(original.id());
      if (at.isPresent()) next.put("at", coordinates(at.get()));
      else next.remove("at");
      fields.add("at");
    }
    if (!box.equals(original.box())) {
      if (!original.box().equals(latest.box())) throw changedNote(original.id());
      if (box.isPresent()) next.put("box", boxMap(box.get()));
      else next.remove("box");
      fields.add("box");
    }
  }

  private static <T> void applyEditField(
      String id,
      T original,
      T latest,
      T updated,
      String key,
      Object encoded,
      Map<String, @Nullable Object> next,
      List<String> fields)
      throws IOException {
    if (Objects.equals(updated, original)) return;
    if (!Objects.equals(original, latest)) throw changedNote(id);
    next.put(key, encoded);
    fields.add(key);
  }

  /// Updates the latest status without replacing the text, coordinates or agent fields.
  public static NoteChange setStatus(Path site, Annotation original, Annotation.Status status)
      throws IOException {
    return legacy(site).setStatus(original, status, NO_INTERLEAVING);
  }

  static NoteChange setStatus(
      Path site, Annotation original, Annotation.Status status, BeforeMove beforeMove)
      throws IOException {
    return legacy(site).setStatus(original, status, beforeMove);
  }

  public NoteChange setStatus(Annotation original, Annotation.Status status) throws IOException {
    return setStatus(original, status, NO_INTERLEAVING);
  }

  private NoteChange setStatus(Annotation original, Annotation.Status status, BeforeMove beforeMove)
      throws IOException {
    return update(
        current -> {
          var entry = requireEntry(current, original.id());
          checkIdentity(original, annotation(entry));
          var next = new LinkedHashMap<String, @Nullable Object>(entry);
          next.put("status", status == Annotation.Status.DONE ? "done" : "open");
          return changeEntry(current, entry, next, List.of("status"));
        },
        beforeMove);
  }

  public static NoteChange remove(Path site, Annotation original) throws IOException {
    return legacy(site).remove(original);
  }

  public NoteChange remove(Annotation original) throws IOException {
    return update(
        current -> {
          var entry = requireEntry(current, original.id());
          if (!original.equals(annotation(entry))) throw changedNote(original.id());
          int index = 0;
          for (var id : current.entries().keySet()) {
            if (id.equals(original.id())) break;
            index++;
          }
          current.entries().remove(original.id());
          return new Change<>(new NoteChange(original, index, entry, null, List.of()), true);
        },
        NO_INTERLEAVING);
  }

  private static void checkIdentity(Annotation original, Annotation latest) throws IOException {
    if (!latest.created().equals(original.created())
        || !latest.proposal().equals(original.proposal())) throw changedNote(original.id());
  }

  private static Map<String, @Nullable Object> requireEntry(Data current, String id)
      throws IOException {
    var entry = current.entries().get(id);
    if (entry == null) throw new IOException("The annotation no longer exists: " + id);
    return entry;
  }

  private static Conflict changedNote(String id) {
    return new Conflict("Annotation " + id + " changed. Studio kept the saved version.");
  }

  public static final class Conflict extends IOException {
    private Conflict(String message) {
      super(message);
    }
  }

  private Change<NoteChange> changeEntry(
      Data current,
      Map<String, @Nullable Object> before,
      Map<String, @Nullable Object> after,
      List<String> fields)
      throws IOException {
    var note = annotation(after);
    current.entries().put(note.id(), after);
    var edit = new NoteChange(note, -1, before, after, fields);
    return new Change<>(edit, edit.changed());
  }

  /// Replays a single affected entry against the latest file, never a whole-file snapshot.
  public final class NoteChange {
    private final Annotation note;
    private final int index;
    // Null before an appended note and after a removed one.
    private final @Nullable Map<String, @Nullable Object> before;
    private final @Nullable Map<String, @Nullable Object> after;
    private final List<String> fields;

    private NoteChange(
        Annotation note,
        int index,
        @Nullable Map<String, @Nullable Object> before,
        @Nullable Map<String, @Nullable Object> after,
        List<String> fields) {
      this.note = note;
      this.index = index;
      this.before = before;
      this.after = after;
      this.fields = fields;
    }

    public Annotation note() {
      return note;
    }

    public boolean changed() {
      return !Objects.equals(before, after);
    }

    public void replay(Path site, boolean redo) throws IOException {
      if (!site.equals(layout.root())) throw changedNote(note.id());
      replay(redo);
    }

    public void replay(boolean redo) throws IOException {
      var expected = redo ? before : after;
      var restored = redo ? after : before;
      change(current -> {
        var id = note.id();
        var entries = current.entries();
        var latest = entries.get(id);
        if (expected == null) {
          if (latest != null) throw changedNote(id);
          insert(entries, Objects.requireNonNull(restored));
        } else if (restored == null) {
          if (!expected.equals(latest)) throw changedNote(id);
          entries.remove(id);
        } else {
          if (latest == null
              || !sameValue(expected, latest, "created")
              || !sameValue(expected, latest, "proposal")) throw changedNote(id);
          for (var field : fields) if (!sameValue(expected, latest, field)) throw changedNote(id);
          for (var field : fields) {
            if (restored.containsKey(field)) latest.put(field, restored.get(field));
            else latest.remove(field);
          }
        }
        return true;
      });
    }

    private void insert(
        LinkedHashMap<String, Map<String, @Nullable Object>> entries,
        Map<String, @Nullable Object> restored) {
      var ordered = new LinkedHashMap<String, Map<String, @Nullable Object>>();
      int current = 0;
      for (var entry : entries.entrySet()) {
        if (current++ == index) ordered.put(note.id(), restored);
        ordered.put(entry.getKey(), entry.getValue());
      }
      ordered.putIfAbsent(note.id(), restored);
      entries.clear();
      entries.putAll(ordered);
    }

    private static boolean sameValue(
        Map<String, @Nullable Object> expected,
        Map<String, @Nullable Object> latest,
        String field) {
      return Objects.equals(expected.get(field), latest.get(field));
    }
  }

  /// Links a note whose element is gone to the one the builder chose, replacing the element, its
  /// file and member address together and keeping the text, point and status.
  public static NoteChange relink(Path site, Annotation original, Target target)
      throws IOException {
    return legacy(site).relink(original, target);
  }

  public NoteChange relink(Annotation original, Target target) throws IOException {
    return update(
        current -> {
          var entry = requireEntry(current, original.id());
          if (!original.equals(annotation(entry))) throw changedNote(original.id());
          var next = new LinkedHashMap<String, @Nullable Object>(entry);
          next.put("element", target.element());
          if (target.file().isPresent()) next.put("file", target.file().get());
          else next.remove("file");
          if (target.part().isPresent()) next.put("address", address(target.part().get()));
          else next.remove("address");
          if (target.kind().isPresent()) next.put(KIND, target.kind().get());
          else next.remove(KIND);
          next.remove("line");
          next.remove(LOST);
          next.remove(UNCERTAIN);
          next.remove(PHYSICAL);
          // A same-target relink is a new association too. Undo restores its previous identity.
          if (layout.world() != null) next.put(REVISION, UUID.randomUUID().toString());
          return changeEntry(
              current,
              entry,
              next,
              List.of(
                  "element", "file", "line", "address", KIND, LOST, UNCERTAIN, PHYSICAL, REVISION));
        },
        NO_INTERLEAVING);
  }

  /// Records missing links only while their original association is still unchanged.
  public static void markLost(Path site, List<Annotation> missing) throws IOException {
    legacy(site).markLost(missing);
  }

  public void markLost(List<Annotation> missing) throws IOException {
    mark(missing, LOST);
  }

  /// Records that a same-named element may have replaced the one each note was on, only while the
  /// note's association is still unchanged. The note keeps its element until the builder relinks.
  public static void markUncertain(Path site, List<Annotation> doubted) throws IOException {
    legacy(site).markUncertain(doubted);
  }

  public void markUncertain(List<Annotation> doubted) throws IOException {
    mark(doubted, UNCERTAIN);
  }

  private void mark(List<Annotation> notes, String flag) throws IOException {
    if (notes.isEmpty()) return;
    change(current -> {
      boolean changed = false;
      for (var original : notes) {
        var entry = current.entries().get(original.id());
        if (entry == null || Boolean.TRUE.equals(entry.get(flag))) continue;
        var latest = annotation(entry);
        if (latest.lostAssociation()
            || original.element().isEmpty()
            || !sameAssociation(original, latest)) continue;
        entry.put(flag, true);
        changed = true;
      }
      return changed;
    });
  }

  /// Whether `latest` is the same note on the same element as `original`. Edits to the text or the
  /// status can coexist with a recorded link state, but a replacement or a relink cannot.
  public static boolean sameAssociation(Annotation original, Annotation latest) {
    return original.created().equals(latest.created())
        && original.proposal().equals(latest.proposal())
        && original.element().equals(latest.element())
        && original.file().equals(latest.file())
        && original.physicalFile() == latest.physicalFile()
        && original.memberAddress().equals(latest.memberAddress());
  }

  /// Whether a declaration matches the note's saved element and design file. Notes saved without a
  /// file still use the element name alone. A declaration can change lines within its file.
  public static boolean matchesDeclaration(Annotation note, String element, String file) {
    return note.element().equals(Optional.of(element))
        && (note.file().isEmpty() || note.file().get().equals(file));
  }

  /// Carries links to the renamed declaration, keeping every other field. Undo supplies `only` so
  /// it moves just the notes carried by the forward step.
  ///
  /// @return the ids of the notes that moved, in file order
  public static List<String> renameElement(
      Path site, String declarationFile, String from, String to, @Nullable Collection<String> only)
      throws IOException {
    return legacy(site).renameElement(declarationFile, from, to, only);
  }

  public List<String> renameElement(
      String declarationFile, String from, String to, @Nullable Collection<String> only)
      throws IOException {
    return update(
        current -> {
          var moved = new ArrayList<String>();
          for (var note : current.annotations()) {
            if (only != null && !only.contains(note.id())) continue;
            if (note.lostAssociation() || !matchesDeclaration(note, from, declarationFile))
              continue;
            // The notes and the entries come from the same read.
            Objects.requireNonNull(current.entries().get(note.id())).put("element", to);
            moved.add(note.id());
          }
          return new Change<>(List.copyOf(moved), !moved.isEmpty());
        },
        NO_INTERLEAVING);
  }

  /// A review's comments end with it; general notes and comments for other proposals survive.
  public static void removeProposal(Path site, long checkpoint) throws IOException {
    legacy(site).removeProposal(checkpoint);
  }

  public void removeProposal(long checkpoint) throws IOException {
    remove(note -> note.proposal().equals(Optional.of(checkpoint)));
  }

  private void remove(Predicate<Annotation> predicate) throws IOException {
    change(current -> {
      boolean changed = false;
      for (var note : current.annotations())
        if (predicate.test(note)) {
          current.entries().remove(note.id());
          changed = true;
        }
      return changed;
    });
  }

  private record Change<T extends @Nullable Object>(T result, boolean changed) {}

  @FunctionalInterface
  private interface Edit<T extends @Nullable Object> {
    Change<T> apply(Data current) throws IOException;
  }

  /** An edit with nothing to report back, which answers whether there is anything to save. */
  @FunctionalInterface
  private interface Alteration {
    boolean apply(Data current) throws IOException;
  }

  private void change(Alteration alteration) throws IOException {
    update(current -> new Change<>(true, alteration.apply(current)), NO_INTERLEAVING);
  }

  private <T extends @Nullable Object> T update(Edit<T> edit, BeforeMove beforeMove)
      throws IOException {
    checkPath();
    return layout.restoring(() -> updateLocked(edit, beforeMove));
  }

  private <T extends @Nullable Object> T updateLocked(Edit<T> edit, BeforeMove beforeMove)
      throws IOException {
    var file = file();
    for (int attempt = 0; attempt < ATTEMPTS; attempt++) {
      var baseline = disk();
      var current =
          data(
              baseline.bytes() == null
                  ? "{\"version\":1,\"annotations\":[]}"
                  : decode(baseline.bytes()));
      var change = edit.apply(current);
      if (!change.changed()) return change.result();
      var output = encode(current);
      // file() is always a name inside the site's folder.
      var folder = Objects.requireNonNull(file.getParent());
      checkPath();
      Files.createDirectories(folder);
      if (layout.world() == null)
        try {
          Files.writeString(folder.resolve(".gitignore"), "*\n", StandardOpenOption.CREATE_NEW);
        } catch (FileAlreadyExistsException exists) {
          // An existing ignore file belongs to its writer.
        }
      var temporary = Files.createTempFile(folder, ".annotations-", ".tmp");
      try {
        Files.writeString(temporary, output, StandardCharsets.UTF_8);
        DurableFiles.force(temporary);
        beforeMove.run();
        var latest = disk();
        if (!baseline.same(latest)) continue;
        // Like StudioDocument, the final read and atomic move are not a filesystem CAS.
        DurableFiles.replace(temporary, file);
        return change.result();
      } finally {
        Files.deleteIfExists(temporary);
      }
    }
    throw new IOException("Annotations kept changing; try saving again.");
  }

  private static String encode(Data current) {
    var root = new LinkedHashMap<>(current.root());
    root.put("annotations", new ArrayList<>(current.entries().values()));
    return Json.encode(root) + "\n";
  }

  private record Disk(byte @Nullable [] bytes, @Nullable FileTime modified) {
    boolean same(Disk other) {
      return Objects.equals(modified, other.modified) && Arrays.equals(bytes, other.bytes);
    }
  }

  private void checkPath() throws IOException {
    layout.checkLayout();
    var world = layout.world();
    if (world != null) {
      var header = Path.of(world.assembly(), "assembly.ae");
      world.checkAssemblyFile(header);
      for (var path : List.of(Path.of("world.ae"), header)) {
        var entry = SitePath.observe(layout.root(), path);
        if (entry == null || !entry.attributes().isRegularFile())
          throw new IOException("Missing world header: " + path);
      }
    }
    for (int i = 1; i <= relative.getNameCount(); i++) {
      var path = relative.subpath(0, i);
      var entry = SitePath.observe(layout.root(), path);
      if (entry == null) return;
      if (!SiteFiles.spelled(layout.root(), SitePath.slashed(path)))
        throw new IOException("Wrong spelling of annotation path: " + path);
      if (path.equals(relative)) {
        if (!entry.attributes().isRegularFile()) throw new IOException("Expected a file: " + path);
        SitePath.requireSingleLink(file(), path);
      }
    }
  }

  private Disk disk() throws IOException {
    var file = file();
    for (int attempt = 0; attempt < ATTEMPTS; attempt++) {
      checkPath();
      try {
        var before = Files.getLastModifiedTime(file);
        var bytes = Files.readAllBytes(file);
        var after = Files.getLastModifiedTime(file);
        checkPath();
        if (before.equals(after)) return new Disk(bytes, after);
      } catch (NoSuchFileException missing) {
        checkPath();
        if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) return new Disk(null, null);
      }
    }
    throw new IOException("Annotations kept changing while reading.");
  }

  private static String decode(byte[] bytes) throws IOException {
    return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
  }
}
