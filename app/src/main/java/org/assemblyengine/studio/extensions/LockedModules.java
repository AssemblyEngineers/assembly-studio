package org.assemblyengine.studio.extensions;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.jar.Manifest;
import java.util.zip.CRC32;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;
import java.util.zip.ZipEntry;
import org.assemblyengine.studio.api.StudioModule;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.extensions.ExtensionCalls.Notice;
import org.assemblyengine.studio.json.Json;
import org.jspecify.annotations.Nullable;

/// Reads the Engine's lock and nested Studio declaration without loading Engine or authoring code.
/// All filesystem and ZIP work belongs to the session's background thread.
final class LockedModules {
  private static final int MAX_LOCK = 1 << 20;
  private static final int MAX_JAR = 128 << 20;
  private static final int MAX_CONTENT = 64 << 20;
  private static final String STUDIO_ENTRY = "META-INF/assembly/studio.jar";
  private static final String SUPPORTED_API = StudioModule.API_VERSION;
  // The versions since 1.6.0 add default methods, so a provider built against one of them keeps
  // answering the callbacks it knows. 2.0.0 also removes the kit format. A module that registers
  // one fails to start and says so, and any other loads.
  private static final List<String> LOADABLE_APIS =
      List.of("1.6.0", "1.7.0", "1.8.0", "2.0.0", "2.1.0", "2.2.0", "2.2.1", SUPPORTED_API);
  private static final String ID = "[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)*";
  private static final String JAVA_NAME = "[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)*";
  private static final String LEVEL =
      "(0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})";

  private LockedModules() {}

  record Module(
      String name,
      String fingerprint,
      String entry,
      String nestedDigest,
      Path cachedJar,
      Map<String, byte[]> entries) {
    Module {
      entries = Map.copyOf(entries);
    }
  }

  /// The modules are in their order, which what they contribute keeps: a required module comes
  /// before the one that requires it, then by component id.
  record Snapshot(
      Optional<String> lockFingerprint,
      Set<String> components,
      List<Module> modules,
      Map<String, Notice> failures,
      boolean versioned,
      boolean malformed) {
    Snapshot {
      components = Set.copyOf(components);
      modules = List.copyOf(modules);
      failures = Collections.unmodifiableMap(new LinkedHashMap<>(failures));
    }

    List<Notice> notices() {
      return List.copyOf(failures.values());
    }
  }

  static Snapshot read(Path site, Path cache) throws IOException {
    return read(site, cache, null);
  }

  static Snapshot read(Path site, Path cache, WorldInspection.@Nullable World world)
      throws IOException {
    var lock = lockBytes(site, world);
    if (lock.isEmpty()) {
      return new Snapshot(Optional.empty(), Set.of(), List.of(), Map.of(), false, false);
    }
    byte[] lockBytes = lock.orElseThrow();
    var fingerprint = Optional.of(digest(lockBytes));
    Map<String, Object> components;
    try {
      components = components(lockBytes, world == null ? "ae.lock" : "world.lock");
    } catch (IOException | IllegalArgumentException failure) {
      if (world == null) throw failure;
      // Keep the bytes' identity so the Engine can report its own lock finding. An unreadable
      // declaration is distinct from an empty lock, even if the Engine replies unexpectedly.
      return new Snapshot(fingerprint, Set.of(), List.of(), Map.of(), false, true);
    }
    return readModules(site, cache, world, fingerprint, components);
  }

  private static Snapshot readModules(
      Path site,
      Path cache,
      WorldInspection.@Nullable World world,
      Optional<String> lockFingerprint,
      Map<String, Object> components) {
    boolean versioned = false;
    List<Module> modules = new ArrayList<>();
    Map<String, Notice> failures = new LinkedHashMap<>();
    Map<String, List<String>> requires = new HashMap<>();
    for (var pin : components.entrySet()) {
      String name = pin.getKey();
      // pins() admits only strings as fingerprints.
      String fingerprint = (String) Objects.requireNonNull(pin.getValue());
      try {
        var component =
            Path.of(
                world == null ? ".ae" : ".ae-world",
                "components",
                fingerprint.substring(7) + ".jar");
        byte[] jar =
            world == null
                ? bytes(site.resolve(component), MAX_JAR)
                : checkedBytes(site, component, MAX_JAR)
                    .orElseThrow(() -> new IOException("Missing component: " + component));
        var entries = verifiedEntries(jar, fingerprint);
        byte[] descriptor = entries.get("component.json");
        if (descriptor == null || descriptor.length > MAX_LOCK) {
          throw new IOException("Missing or oversized component.json");
        }
        var declaration = object(Json.parse(utf8(descriptor)), "component.json");
        versioned |=
            declaration.containsKey("minimumVersions")
                || declaration.containsKey("compatibleSince");
        var metadata = metadata(declaration);
        if (!name.equals(metadata.get("id")))
          throw new IOException("Component id does not match ae.lock");
        // metadata() requires this member and checks that it lists names.
        var listed = (List<?>) Objects.requireNonNull(metadata.get("requires"));
        requires.put(name, listed.stream().map(String.class::cast).toList());
        if (!metadata.containsKey("studio")) continue;
        Map<String, Object> studio = object(metadata.get("studio"), "studio");
        if (!LOADABLE_APIS.contains(studio.get("api"))) {
          failures.put(
              name,
              new Notice(
                  "This version of "
                      + name
                      + " doesn’t work with Studio. Install a compatible version before reopening the site.",
                  "Extension Studio API: "
                      + studio.get("api")
                      + "\nStudio supports: "
                      + String.join(", ", LOADABLE_APIS)));
          continue;
        }
        byte[] nested = entries.get(STUDIO_ENTRY);
        if (nested == null)
          throw new IOException("Declared Studio part is missing " + STUDIO_ENTRY);
        String nestedDigest = digest(nested);
        Map<String, byte[]> studioEntries = archive(nested, true);
        // metadata() checked the Studio entry of a component that declares a Studio part.
        String entry = (String) Objects.requireNonNull(studio.get("entry"));
        if (!studioEntries.containsKey(entry.replace('.', '/') + ".class")) {
          throw new IOException("Studio entry class is absent from its nested jar");
        }
        Path cached = extract(cache, nestedDigest, nested);
        modules.add(new Module(name, fingerprint, entry, nestedDigest, cached, studioEntries));
      } catch (IOException | IllegalArgumentException failure) {
        failures.put(
            name,
            new Notice("Studio couldn’t load " + name + ".", ExtensionCalls.details(failure)));
      }
    }
    return new Snapshot(
        lockFingerprint,
        components.keySet(),
        ordered(modules, requires),
        failures,
        versioned,
        false);
  }

  private static Map<String, byte[]> verifiedEntries(byte[] jar, String fingerprint)
      throws IOException {
    String actual = "sha256:" + digest(jar);
    if (!fingerprint.equals(actual)) {
      throw new IOException(
          "Component fingerprint does not match ae.lock."
              + "\nExpected fingerprint: "
              + fingerprint
              + "\nFile fingerprint: "
              + actual);
    }
    return archive(jar, false);
  }

  private static Map<String, Object> components(byte[] bytes, String name) throws IOException {
    var lock = object(Json.parse(utf8(bytes)), name);
    var members = Set.of("components", "libraries");
    exact(lock, members, members, name);
    pins(lock.get("libraries"));
    return pins(lock.get("components"));
  }

  private static List<Module> ordered(List<Module> modules, Map<String, List<String>> requires) {
    var waiting = new TreeMap<String, Module>();
    modules.forEach(module -> waiting.put(module.name(), module));
    Map<String, Set<String>> needs = new HashMap<>();
    waiting.keySet().forEach(name -> needs.put(name, required(name, requires)));
    var ordered = new ArrayList<Module>();
    while (!waiting.isEmpty()) {
      var next =
          waiting.keySet().stream()
              // needs has an entry for every name that waits.
              .filter(name ->
                  Collections.disjoint(Objects.requireNonNull(needs.get(name)), waiting.keySet()))
              .findFirst()
              .orElseGet(() -> firstOfACycle(waiting.navigableKeySet(), needs));
      ordered.add(waiting.remove(next));
    }
    return ordered;
  }

  // Components that require each other have no first one. The lowest id goes among those whose
  // waiting requirements all require it back, so a module that only requires a cycle waits for it.
  private static String firstOfACycle(Set<String> waiting, Map<String, Set<String>> needs) {
    return waiting.stream()
        .filter(name ->
            Objects.requireNonNull(needs.get(name)).stream()
                .filter(waiting::contains)
                .allMatch(other -> Objects.requireNonNull(needs.get(other)).contains(name)))
        .findFirst()
        .orElseThrow();
  }

  // A requirement can run through a component that has no Studio part.
  private static Set<String> required(String name, Map<String, List<String>> requires) {
    var found = new HashSet<String>();
    var next = new ArrayDeque<>(requires.getOrDefault(name, List.of()));
    while (!next.isEmpty()) {
      var id = next.pop();
      if (found.add(id)) next.addAll(requires.getOrDefault(id, List.of()));
    }
    found.remove(name);
    return found;
  }

  static Optional<String> lockFingerprint(Path site) throws IOException {
    return lockFingerprint(site, null);
  }

  static Optional<String> lockFingerprint(Path site, WorldInspection.@Nullable World world)
      throws IOException {
    return lockBytes(site, world).map(LockedModules::digest);
  }

  private static Optional<byte[]> lockBytes(Path site, WorldInspection.@Nullable World world)
      throws IOException {
    if (world != null) {
      world.checkCurrent();
      return checkedBytes(site, Path.of("world.lock"), MAX_LOCK);
    }
    Path lock = site.resolve("ae.lock");
    return Files.exists(lock, LinkOption.NOFOLLOW_LINKS)
        ? Optional.of(bytes(lock, MAX_LOCK))
        : Optional.empty();
  }

  private static Optional<byte[]> checkedBytes(Path root, Path relative, int limit)
      throws IOException {
    var file = SitePath.observe(root, relative);
    if (file == null) return Optional.empty();
    SitePath.requireSingleLink(root.resolve(relative), relative);
    return Optional.of(file.readBytes(limit));
  }

  private static Path extract(Path cache, String digest, byte[] nested) throws IOException {
    Files.createDirectories(cache);
    Path target = cache.resolve(digest + ".jar");
    if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
      if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
        throw new IOException("Studio cache entry is not a regular file");
      }
      if (digest.equals(digest(bytes(target, MAX_CONTENT)))) return target;
    }
    Path temporary = Files.createTempFile(cache, digest, ".tmp");
    try {
      Files.write(temporary, nested);
      if (!digest.equals(digest(bytes(temporary, MAX_CONTENT)))) {
        throw new IOException("Extracted Studio jar digest does not match");
      }
      Files.move(
          temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      if (!digest.equals(digest(bytes(target, MAX_CONTENT)))) {
        throw new IOException("Cached Studio jar digest does not match");
      }
      return target;
    } finally {
      Files.deleteIfExists(temporary);
    }
  }

  private static Map<String, byte[]> archive(byte[] bytes, boolean studio) throws IOException {
    Map<String, byte[]> entries = unpack(bytes);
    for (var entry : entries.entrySet()) {
      String name = entry.getKey();
      if (name.startsWith("META-INF/versions/"))
        throw new IOException("Multi-release jars are unsupported");
      if (studio && name.startsWith("org/assemblyengine/studio/api/") && name.endsWith(".class")) {
        throw new IOException("Studio jar must not define Studio API classes");
      }
      if (name.equalsIgnoreCase("META-INF/MANIFEST.MF")) {
        Manifest manifest = new Manifest(new ByteArrayInputStream(entry.getValue()));
        if (manifest.getMainAttributes().getValue("Class-Path") != null) {
          throw new IOException("Jar manifest Class-Path is forbidden");
        }
      }
    }
    return entries;
  }

  private static Map<String, byte[]> unpack(byte[] bytes) throws IOException {
    // Follow the central directory so a truncated stream of local headers cannot lead ZIP readers
    // to choose different Studio parts.
    ByteBuffer zip = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
    JarDirectory directory = JarDirectory.read(zip);
    int position = directory.start();
    Map<String, byte[]> entries = new HashMap<>();
    Set<String> classes = new HashSet<>();
    long total = 0;
    for (int index = 0; index < directory.count(); index++) {
      JarEntry entry = JarEntry.read(zip, directory, position, total);
      String name = entry.name();
      if (entries.containsKey(name)) throw new IOException("Duplicate jar entry " + name);
      if (name.endsWith(".class")
          && !name.startsWith("META-INF/")
          && !classes.add(name.substring(0, name.length() - 6).replace('/', '.'))) {
        throw new IOException("Duplicate jar class " + name);
      }
      entries.put(name, entry.content(bytes));
      total += entry.length();
      position = entry.next();
    }
    if (position != directory.end() || entries.isEmpty())
      throw new IOException("Invalid or empty jar directory");
    return entries;
  }

  private record JarDirectory(int start, int end, int count) {
    private static final int DISK_NUMBER = 4;
    private static final int DIRECTORY_DISK = 6;
    private static final int MAX_COMMENT_SIZE = 65_535;

    static JarDirectory read(ByteBuffer zip) throws IOException {
      int end = findEnd(zip);
      if (end < 0
          || u16(zip, end + DISK_NUMBER) != 0
          || u16(zip, end + DIRECTORY_DISK) != 0
          || u16(zip, end + ZipEntry.ENDSUB) != u16(zip, end + ZipEntry.ENDTOT)) {
        throw new IOException("Invalid jar directory");
      }
      long start = u32(zip, end + ZipEntry.ENDOFF);
      if (start + u32(zip, end + ZipEntry.ENDSIZ) != end)
        throw new IOException("Invalid jar directory bounds");
      return new JarDirectory((int) start, end, u16(zip, end + ZipEntry.ENDTOT));
    }

    private static int findEnd(ByteBuffer zip) {
      int last = zip.limit() - ZipEntry.ENDHDR;
      for (int offset = last; offset >= Math.max(0, last - MAX_COMMENT_SIZE); offset--) {
        if (zip.getInt(offset) == ZipEntry.ENDSIG
            && offset + u16(zip, offset + ZipEntry.ENDCOM) == last) return offset;
      }
      return -1;
    }
  }

  /// Entry offsets and lengths have been bounded against the central directory and size budget.
  private record JarEntry(
      String name, int next, int data, int length, int compressed, int method, long checksum) {

    static JarEntry read(ByteBuffer zip, JarDirectory directory, int position, long total)
        throws IOException {
      if (position < 0
          || (long) position + ZipEntry.CENHDR > directory.end()
          || zip.getInt(position) != ZipEntry.CENSIG) {
        throw new IOException("Invalid jar central header");
      }
      int nameLength = u16(zip, position + ZipEntry.CENNAM);
      int nameOffset = position + ZipEntry.CENHDR;
      long next =
          (long) nameOffset
              + nameLength
              + u16(zip, position + ZipEntry.CENEXT)
              + u16(zip, position + ZipEntry.CENCOM);
      long length = u32(zip, position + ZipEntry.CENLEN);
      long compressed = u32(zip, position + ZipEntry.CENSIZ);
      int method = u16(zip, position + ZipEntry.CENHOW);
      long local = u32(zip, position + ZipEntry.CENOFF);
      if (next > directory.end()
          || total + length > MAX_CONTENT
          || (u16(zip, position + ZipEntry.CENFLG) & 1) != 0
          || (method != ZipEntry.STORED && method != ZipEntry.DEFLATED)
          || local + ZipEntry.LOCHDR > directory.start()
          || zip.getInt((int) local) != ZipEntry.LOCSIG) {
        throw new IOException("Invalid or oversized jar entry");
      }
      int data =
          dataOffset(zip, directory.start(), (int) local, compressed, nameOffset, nameLength);
      String name = utf8(Arrays.copyOfRange(zip.array(), nameOffset, nameOffset + nameLength));
      return new JarEntry(
          name,
          (int) next,
          data,
          (int) length,
          (int) compressed,
          method,
          u32(zip, position + ZipEntry.CENCRC));
    }

    private static int dataOffset(
        ByteBuffer zip,
        int centralStart,
        int local,
        long compressed,
        int nameOffset,
        int nameLength)
        throws IOException {
      int localNameOffset = local + ZipEntry.LOCHDR;
      int localNameLength = u16(zip, local + ZipEntry.LOCNAM);
      long data = (long) localNameOffset + localNameLength + u16(zip, local + ZipEntry.LOCEXT);
      byte[] bytes = zip.array();
      if (data + compressed > centralStart
          || localNameLength != nameLength
          || !Arrays.equals(
              bytes,
              nameOffset,
              nameOffset + nameLength,
              bytes,
              localNameOffset,
              localNameOffset + localNameLength)) {
        throw new IOException("Jar local and central entries disagree");
      }
      return (int) data;
    }

    byte[] content(byte[] bytes) throws IOException {
      byte[] content = method == ZipEntry.STORED ? stored(bytes) : inflated(bytes);
      CRC32 crc = new CRC32();
      crc.update(content);
      if (crc.getValue() != checksum) throw new IOException("Jar entry CRC does not match");
      return content;
    }

    private byte[] stored(byte[] bytes) throws IOException {
      if (compressed != length) throw new IOException("Invalid stored jar entry");
      return Arrays.copyOfRange(bytes, data, data + length);
    }

    private byte[] inflated(byte[] bytes) throws IOException {
      byte[] content = new byte[length];
      Inflater inflater = new Inflater(true);
      try {
        inflater.setInput(bytes, data, compressed);
        int written = 0;
        while (written < content.length && !inflater.finished()) {
          int count = inflater.inflate(content, written, content.length - written);
          if (count == 0) throw new IOException("Incomplete deflated jar entry");
          written += count;
        }
        if (inflater.inflate(new byte[1]) != 0
            || written != content.length
            || !inflater.finished()
            || inflater.getRemaining() != 0) {
          throw new IOException("Invalid deflated jar entry length");
        }
        return content;
      } catch (DataFormatException failure) {
        throw new IOException("Invalid deflated jar entry", failure);
      } finally {
        inflater.end();
      }
    }
  }

  private static int u16(ByteBuffer bytes, int offset) {
    return Short.toUnsignedInt(bytes.getShort(offset));
  }

  private static long u32(ByteBuffer bytes, int offset) {
    return Integer.toUnsignedLong(bytes.getInt(offset));
  }

  private static Map<String, Object> metadata(Map<String, Object> metadata) throws IOException {
    exact(
        metadata,
        Set.of(
            "id",
            "api",
            "requires",
            "exports",
            "entry",
            "authoring",
            "studio",
            "minimumVersions",
            "compatibleSince"),
        Set.of("id", "api", "requires", "exports", "entry"),
        "component.json");
    matching(metadata.get("id"), ID, "component id");
    matching(metadata.get("api"), LEVEL, "Engine API level");
    matching(metadata.get("entry"), JAVA_NAME, "Engine entry");
    names(metadata.get("requires"), ID, "requires");
    names(metadata.get("exports"), JAVA_NAME, "exports");
    if (metadata.containsKey("authoring")) {
      Map<String, Object> authoring = object(metadata.get("authoring"), "authoring");
      exact(
          authoring,
          Set.of("api", "entry", "exports"),
          Set.of("api", "entry", "exports"),
          "authoring");
      matching(authoring.get("api"), LEVEL, "authoring API level");
      matching(authoring.get("entry"), JAVA_NAME, "authoring entry");
      names(authoring.get("exports"), JAVA_NAME, "authoring exports");
    }
    if (metadata.containsKey("studio")) {
      Map<String, Object> studio = object(metadata.get("studio"), "studio");
      exact(studio, Set.of("api", "entry"), Set.of("api", "entry"), "studio");
      matching(studio.get("api"), LEVEL, "Studio API level");
      matching(studio.get("entry"), JAVA_NAME, "Studio entry");
    }
    return metadata;
  }

  private static Map<String, Object> pins(@Nullable Object value) throws IOException {
    Map<String, Object> pins = object(value, "lock pins");
    for (var pin : pins.entrySet()) {
      matching(pin.getKey(), ID, "locked id");
      matching(pin.getValue(), "sha256:[0-9a-f]{64}", "locked fingerprint");
    }
    return pins;
  }

  private static void names(@Nullable Object value, String pattern, String label)
      throws IOException {
    if (!(value instanceof List<?> names)) throw new IOException("Invalid " + label);
    Set<String> unique = new HashSet<>();
    for (Object name : names) {
      String text = matching(name, pattern, label);
      if (!unique.add(text)) throw new IOException("Duplicate " + label);
    }
  }

  private static String matching(@Nullable Object value, String pattern, String label)
      throws IOException {
    if (!(value instanceof String text) || !text.matches(pattern))
      throw new IOException("Invalid " + label);
    return text;
  }

  private static void exact(
      Map<String, Object> value, Set<String> allowed, Set<String> required, String label)
      throws IOException {
    if (!allowed.containsAll(value.keySet()) || !value.keySet().containsAll(required)) {
      throw new IOException("Invalid members in " + label);
    }
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> object(@Nullable Object value, String label)
      throws IOException {
    if (!(value instanceof Map<?, ?>)) throw new IOException("Invalid " + label);
    return (Map<String, Object>) value;
  }

  private static byte[] bytes(Path path, int maximum) throws IOException {
    if (!Files.isRegularFile(path) || Files.size(path) > maximum) {
      throw new IOException("Missing, non-file or oversized " + path.getFileName());
    }
    try (var input = Files.newInputStream(path)) {
      byte[] bytes = input.readNBytes(maximum + 1);
      if (bytes.length > maximum) throw new IOException("Oversized " + path.getFileName());
      return bytes;
    }
  }

  private static String utf8(byte[] bytes) throws IOException {
    try {
      return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
    } catch (CharacterCodingException failure) {
      throw new IOException("Malformed UTF-8", failure);
    }
  }

  static String digest(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException unavailable) {
      throw new AssertionError("JDK lacks SHA-256", unavailable);
    }
  }
}
