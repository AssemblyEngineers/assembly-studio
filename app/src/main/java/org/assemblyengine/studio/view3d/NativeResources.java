package org.assemblyengine.studio.view3d;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.LinkedHashSet;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL32C;
import org.lwjgl.system.MemoryUtil;

/// Where Studio makes and frees what a renderer holds outside the Java heap: the context and pixel
/// format, every GL object and every off-heap block. One place for them, so a test can tell exactly
/// what a renderer that ended left behind. It tells of Studio's own calls, not of what the driver
/// holds on their behalf.
///
/// Allocate and free through here and nowhere else, which a test holds `view3d` to. The GL methods
/// need the context current.
final class NativeResources {
  /// What is told apart. GL names are counted by kind, since two kinds may share a name.
  enum Kind {
    CONTEXT,
    PIXEL_FORMAT,
    BUFFER,
    TEXTURE,
    RENDERBUFFER,
    FRAMEBUFFER,
    VERTEX_ARRAY,
    PROGRAM,
    SHADER,
    QUERY,
    SYNC,
    MEMORY
  }

  /// Told of each call, on the thread that makes it.
  interface Watcher {
    /// Before an allocation. Throwing stands for the allocation failing, and nothing is made.
    default void making(Kind kind) {}

    void made(Kind kind, long handle);

    void freed(Kind kind, long handle);

    /// [Start#rollback] freed what no owner of a failed start held. After a start that succeeded
    /// there is none, so one then is an owner that forgot.
    default void rolledBack(Kind kind, long handle) {}
  }

  /// Set by a test, and null in the app.
  static volatile @Nullable Watcher watcher;

  private record Held(Kind kind, long handle) {}

  // What the thread has made while it records, or null. See record().
  private static final ThreadLocal<Set<Held>> RECORDING = new ThreadLocal<>();

  private NativeResources() {}

  /// The GL objects a thread makes while it starts, so a start that fails halfway can delete those
  /// that no owner got as far as holding.
  static final class Start {
    private final Set<Held> held = new LinkedHashSet<>();

    /// The start succeeded: what was made now belongs to the objects that hold it.
    void keep() {
      RECORDING.remove();
      held.clear();
    }

    /// Deletes what is left of an unfinished start, after its owners have released what they hold.
    /// Does nothing after [#keep].
    void rollback() {
      RECORDING.remove();
      var listening = watcher;
      for (var one : held.toArray(Held[]::new))
        if (delete(one) && listening != null) listening.rolledBack(one.kind(), one.handle());
      held.clear();
    }

    /// Deletes a GL object, and says whether it was one.
    private boolean delete(Held one) {
      int name = (int) one.handle();
      switch (one.kind()) {
        case BUFFER -> deleteBuffer(name);
        case TEXTURE -> deleteTexture(name);
        case RENDERBUFFER -> deleteRenderbuffer(name);
        case FRAMEBUFFER -> deleteFramebuffer(name);
        case VERTEX_ARRAY -> deleteVertexArray(name);
        case PROGRAM -> deleteProgram(name);
        case SHADER -> deleteShader(name);
        case QUERY -> deleteQuery(name);
        case SYNC -> deleteSync(one.handle());
        // The context's owner closes it, and every off-heap block is freed where it is taken.
        case CONTEXT, PIXEL_FORMAT, MEMORY -> {
          return false;
        }
      }
      return true;
    }
  }

  /// Records what this thread makes until [Start#keep] or [Start#rollback].
  static Start record() {
    var start = new Start();
    RECORDING.set(start.held);
    return start;
  }

  static void making(Kind kind) {
    var listening = watcher;
    if (listening != null) listening.making(kind);
  }

  static void made(Kind kind, long handle) {
    var recording = RECORDING.get();
    if (recording != null) recording.add(new Held(kind, handle));
    var listening = watcher;
    if (listening != null) listening.made(kind, handle);
  }

  static void freed(Kind kind, long handle) {
    // GL ignores a delete of no object, so there is nothing to account for.
    if (handle == 0) return;
    var recording = RECORDING.get();
    if (recording != null) recording.remove(new Held(kind, handle));
    var listening = watcher;
    if (listening != null) listening.freed(kind, handle);
  }

  static int newBuffer() {
    making(Kind.BUFFER);
    int name = GL15C.glGenBuffers();
    made(Kind.BUFFER, name);
    return name;
  }

  static void deleteBuffer(int name) {
    GL15C.glDeleteBuffers(name);
    freed(Kind.BUFFER, name);
  }

  static int newTexture() {
    making(Kind.TEXTURE);
    int name = GL30C.glGenTextures();
    made(Kind.TEXTURE, name);
    return name;
  }

  static void deleteTexture(int name) {
    GL30C.glDeleteTextures(name);
    freed(Kind.TEXTURE, name);
  }

  static int newRenderbuffer() {
    making(Kind.RENDERBUFFER);
    int name = GL30C.glGenRenderbuffers();
    made(Kind.RENDERBUFFER, name);
    return name;
  }

  static void deleteRenderbuffer(int name) {
    GL30C.glDeleteRenderbuffers(name);
    freed(Kind.RENDERBUFFER, name);
  }

  static int newFramebuffer() {
    making(Kind.FRAMEBUFFER);
    int name = GL30C.glGenFramebuffers();
    made(Kind.FRAMEBUFFER, name);
    return name;
  }

  static void deleteFramebuffer(int name) {
    GL30C.glDeleteFramebuffers(name);
    freed(Kind.FRAMEBUFFER, name);
  }

  static int newVertexArray() {
    making(Kind.VERTEX_ARRAY);
    int name = GL30C.glGenVertexArrays();
    made(Kind.VERTEX_ARRAY, name);
    return name;
  }

  static void deleteVertexArray(int name) {
    GL30C.glDeleteVertexArrays(name);
    freed(Kind.VERTEX_ARRAY, name);
  }

  static int newProgram() {
    making(Kind.PROGRAM);
    int name = GL20C.glCreateProgram();
    made(Kind.PROGRAM, name);
    return name;
  }

  static void deleteProgram(int name) {
    GL20C.glDeleteProgram(name);
    freed(Kind.PROGRAM, name);
  }

  static int newShader(int type) {
    making(Kind.SHADER);
    int name = GL20C.glCreateShader(type);
    made(Kind.SHADER, name);
    return name;
  }

  static void deleteShader(int name) {
    GL20C.glDeleteShader(name);
    freed(Kind.SHADER, name);
  }

  static int newQuery() {
    making(Kind.QUERY);
    int name = GL15C.glGenQueries();
    made(Kind.QUERY, name);
    return name;
  }

  static void deleteQuery(int name) {
    GL15C.glDeleteQueries(name);
    freed(Kind.QUERY, name);
  }

  /// A fence behind the commands issued so far.
  static long newFence() {
    making(Kind.SYNC);
    long sync = GL32C.glFenceSync(GL32C.GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
    made(Kind.SYNC, sync);
    return sync;
  }

  static void deleteSync(long sync) {
    GL32C.glDeleteSync(sync);
    freed(Kind.SYNC, sync);
  }

  static ByteBuffer alloc(int bytes) {
    making(Kind.MEMORY);
    var block = MemoryUtil.memAlloc(bytes);
    made(Kind.MEMORY, MemoryUtil.memAddress(block, 0));
    return block;
  }

  static ByteBuffer calloc(int bytes) {
    making(Kind.MEMORY);
    var block = MemoryUtil.memCalloc(bytes);
    made(Kind.MEMORY, MemoryUtil.memAddress(block, 0));
    return block;
  }

  static IntBuffer allocInts(int ints) {
    making(Kind.MEMORY);
    var block = MemoryUtil.memAllocInt(ints);
    made(Kind.MEMORY, MemoryUtil.memAddress(block, 0));
    return block;
  }

  /// Frees a block from [#alloc] or [#calloc], wherever its position is by now.
  static void free(ByteBuffer block) {
    long address = MemoryUtil.memAddress(block, 0);
    MemoryUtil.memFree(block);
    freed(Kind.MEMORY, address);
  }

  /// Frees a block from [#allocInts], wherever its position is by now.
  static void free(IntBuffer block) {
    long address = MemoryUtil.memAddress(block, 0);
    MemoryUtil.memFree(block);
    freed(Kind.MEMORY, address);
  }
}
