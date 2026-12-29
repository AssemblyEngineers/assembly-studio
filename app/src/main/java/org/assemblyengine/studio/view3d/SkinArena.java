package org.assemblyengine.studio.view3d;

import static org.assemblyengine.studio.view3d.NativeResources.alloc;
import static org.assemblyengine.studio.view3d.NativeResources.allocInts;
import static org.assemblyengine.studio.view3d.NativeResources.calloc;
import static org.assemblyengine.studio.view3d.NativeResources.deleteBuffer;
import static org.assemblyengine.studio.view3d.NativeResources.deleteVertexArray;
import static org.assemblyengine.studio.view3d.NativeResources.free;
import static org.assemblyengine.studio.view3d.NativeResources.newBuffer;
import static org.assemblyengine.studio.view3d.NativeResources.newVertexArray;
import static org.lwjgl.opengl.GL11C.GL_FLOAT;
import static org.lwjgl.opengl.GL11C.GL_TRIANGLES;
import static org.lwjgl.opengl.GL11C.GL_UNSIGNED_BYTE;
import static org.lwjgl.opengl.GL11C.GL_UNSIGNED_INT;
import static org.lwjgl.opengl.GL11C.GL_UNSIGNED_SHORT;
import static org.lwjgl.opengl.GL11C.glDrawElements;
import static org.lwjgl.opengl.GL15C.GL_ARRAY_BUFFER;
import static org.lwjgl.opengl.GL15C.GL_ELEMENT_ARRAY_BUFFER;
import static org.lwjgl.opengl.GL15C.GL_STATIC_DRAW;
import static org.lwjgl.opengl.GL15C.glBindBuffer;
import static org.lwjgl.opengl.GL15C.glBufferData;
import static org.lwjgl.opengl.GL15C.glBufferSubData;
import static org.lwjgl.opengl.GL20C.glEnableVertexAttribArray;
import static org.lwjgl.opengl.GL20C.glUniform3f;
import static org.lwjgl.opengl.GL20C.glVertexAttribPointer;
import static org.lwjgl.opengl.GL30C.glBindVertexArray;
import static org.lwjgl.opengl.GL30C.glVertexAttribIPointer;
import static org.lwjgl.opengl.GL31C.GL_COPY_WRITE_BUFFER;

import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/// The skins of far tiles, kept in a few shared buffers so that a view of the whole region is a few
/// dozen draw calls and not a thousand.
///
/// A call to draw a tile cost ten to fifteen microseconds on the machines measured, whatever it
/// drew, and the 625 tiles of a region of 10,000 chunks, with the water of half of them, were more
/// than all the rest of the frame. A skin is small, so the skins of a block of 4 by 4 tiles are
/// laid side by side in one buffer for their opaque quads and one for their water, with their
/// positions as floats counted from the first skin's corner, and a block in view is drawn in one
/// call. A block outside the view is not drawn. The room for a tile that goes is zeroed, so a
/// buffer is always drawn from its start to the end of the room taken, and the quads of a tile that
/// is gone are no quads.
///
/// Every method runs on the render thread, with the context current.
final class SkinArena {
  /// The tiles on a side of a block that shares buffers.
  static final int BLOCK_TILES = 4;

  /// The bytes of a vertex here: three floats for the position, the tint, the texture coordinates,
  /// the flags and two bytes to keep every attribute at a multiple of its own size.
  static final int VERTEX_BYTES = 24;

  /// The most vertices of a buffer. A skin of real hills is about 3,200 quads with its walls and
  /// 4,100 at most, so a block of 16 of them holds up to 262,000 opaque vertices.
  private static final int OPAQUE_VERTICES = 288 * 1024;

  private static final int WATER_VERTICES = 64 * 1024;

  /// A buffer is made with room for this many vertices, and its size is always a multiple of it.
  /// Made at its most from the start, the buffers of a view of 1,024 tiles were 480 MiB on the
  /// graphics card whatever was in them: a block at the edge of the view holds a tile or two, and a
  /// tile of flat ground or of open water is a fraction of one of hills.
  static final int GROWTH_VERTICES = 32 * 1024;

  /// The vertices a buffer of `capacity` has once it holds `needed`, or -1 when `needed` is more
  /// than `most`.
  ///
  /// A buffer that is full is made half as large again, or as large as is needed when that is more.
  /// Growing writes everything the buffer holds again ([Page#resize]), so a buffer given one step
  /// at a time wrote its first skins once for every step: four times its most in all by the time it
  /// was full. Grown by a share of its size, all it ever writes again is little more than twice
  /// what it ends up holding, and the room not yet used is about a third of it at most.
  static int grown(int capacity, int needed, int most) {
    if (needed > most) return -1;
    if (needed <= capacity) return capacity;
    long larger = Math.max(needed, capacity + capacity / 2L);
    return (int) Math.min(most, (larger + GROWTH_VERTICES - 1) / GROWTH_VERTICES * GROWTH_VERTICES);
  }

  /// How the arena holds the mesh of a skin it has written, to write it again when its buffer
  /// grows. It holds it weakly ([Piece]). The collector takes a mesh at a moment of its own, so a
  /// test puts a holder here that lets go when the test says, to see a buffer grow over a mesh that
  /// is gone. Each test class runs in a process of its own.
  static volatile java.util.function.Function<TileMesh, java.util.function.Supplier<TileMesh>>
      holding = SkinArena::weakly;

  static java.util.function.Supplier<TileMesh> weakly(TileMesh mesh) {
    return new WeakReference<>(mesh)::get;
  }

  /// Room is given in multiples of this many vertices, so a freed piece fits another tile.
  private static final int CLASS = 256;

  /// The quads of a mesh that lie in a page, from its vertex `at`.
  ///
  /// The mesh is held weakly, as the scene holds the mesh of every tile it has sent: its vertices
  /// are direct memory that the cache's budget bounds, and a strong reference kept a mesh the
  /// source had dropped.
  private record Piece(java.util.function.Supplier<TileMesh> mesh, int firstQuad, int quads) {}

  /// A buffer, an array that reads it and the room taken from the front of it.
  private final class Page {
    final int array;
    final int most;
    int buffer;
    int capacity;
    int next;
    final Map<Integer, ArrayDeque<Integer>> free = new HashMap<>();
    final Map<Integer, Piece> pieces = new HashMap<>();

    Page(int array, int most) {
      this.array = array;
      this.most = most;
    }

    /// The first vertex of room for `size`, or -1. The buffer is made larger when it has to be.
    int take(int size) {
      var gone = free.get(size);
      if (gone != null && !gone.isEmpty()) return gone.poll();
      int needed = grown(capacity, next + size, most);
      if (needed < 0) return -1;
      if (needed > capacity) resize(needed);
      int at = next;
      next += size;
      return at;
    }

    /// Gives the page a buffer of `vertices` with what the old one held, and points the array at
    /// it. The room past what is taken is never drawn, so nothing is written there.
    ///
    /// What the old buffer held is written again from the meshes, and not copied on the graphics
    /// card: the macOS driver has no copy between buffers and says so in the log. The room of a
    /// skin that is gone is zeros, as it was. So is the room of a skin whose mesh the source has
    /// dropped and the collector taken, which the scene is about to take out or to draw anew.
    private void resize(int vertices) {
      int fresh = newBuffer();
      glBindVertexArray(array);
      glBindBuffer(GL_ARRAY_BUFFER, fresh);
      glBufferData(GL_ARRAY_BUFFER, (long) vertices * VERTEX_BYTES, GL_STATIC_DRAW);
      if (buffer != 0) {
        if (next > 0) {
          ByteBuffer held = calloc(next * VERTEX_BYTES).order(ByteOrder.LITTLE_ENDIAN);
          try {
            for (var piece : pieces.entrySet()) {
              var mesh = piece.getValue().mesh().get();
              if (mesh == null) continue;
              held.position(piece.getKey() * VERTEX_BYTES);
              fill(held, mesh, piece.getValue().firstQuad(), piece.getValue().quads());
            }
            held.position(0);
            glBufferSubData(GL_ARRAY_BUFFER, 0, held);
            sentBytes += held.remaining();
          } finally {
            free(held);
          }
        }
        deleteBuffer(buffer);
      }
      glVertexAttribPointer(0, 3, GL_FLOAT, false, VERTEX_BYTES, 0);
      glVertexAttribPointer(1, 2, GL_UNSIGNED_SHORT, true, VERTEX_BYTES, 16);
      glVertexAttribIPointer(2, 1, GL_UNSIGNED_SHORT, VERTEX_BYTES, 20);
      glVertexAttribPointer(3, 4, GL_UNSIGNED_BYTE, true, VERTEX_BYTES, 12);
      for (int attribute = 0; attribute < 4; attribute++) glEnableVertexAttribArray(attribute);
      buffer = fresh;
      capacity = vertices;
    }

    void give(int size, int at) {
      pieces.remove(at);
      free.computeIfAbsent(size, k -> new ArrayDeque<>()).add(at);
    }
  }

  /// The skins of one block of tiles, and where they all are.
  private static final class Block {
    @Nullable Page opaque;
    @Nullable Page water;
    int tiles;
    long minX = Long.MAX_VALUE;
    long maxX = Long.MIN_VALUE;
    int minY = Integer.MAX_VALUE;
    int maxY = Integer.MIN_VALUE;
    long minZ = Long.MAX_VALUE;
    long maxZ = Long.MIN_VALUE;
  }

  /// Where one skin is.
  static final class Slot {
    private final Block block;
    private final int opaque;
    private final int opaqueSize;
    private final int water;
    private final int waterSize;

    private Slot(Block block, int opaque, int opaqueSize, int water, int waterSize) {
      this.block = block;
      this.opaque = opaque;
      this.opaqueSize = opaqueSize;
      this.water = water;
      this.waterSize = waterSize;
    }
  }

  private final Map<Long, Block> blocks = new HashMap<>();
  private final int origin;
  private int indices;
  private int indexedQuads;
  private long originX;
  private long originZ;
  private boolean counted;
  private long sentBytes;

  /// @param origin the location of the shader's uniform for the tile origin, which is set to the
  ///   corner the positions here count from
  SkinArena(int origin) {
    this.origin = origin;
  }

  /// Puts a skin in its block's buffers and says where, or returns null when there is no room, in
  /// which case the tile is drawn as any other.
  @Nullable Slot add(TileMesh mesh) {
    int quads = mesh.quadCount();
    int water = mesh.translucentQuads();
    int opaqueSize = size((quads - water) * 4);
    int waterSize = size(water * 4);
    if (opaqueSize > OPAQUE_VERTICES || waterSize > WATER_VERTICES) return null;
    if (!counted) {
      counted = true;
      originX = mesh.bounds().ox();
      originZ = mesh.bounds().oz();
    }
    var bounds = mesh.bounds();
    long key =
        ((long) Math.floorDiv(bounds.ox(), TilePlan.TILE_BLOCKS * BLOCK_TILES) << 32)
            ^ (Math.floorDiv(bounds.oz(), TilePlan.TILE_BLOCKS * BLOCK_TILES) & 0xffffffffL);
    var block = blocks.computeIfAbsent(key, k -> new Block());
    if (block.opaque == null) block.opaque = page(OPAQUE_VERTICES);
    int at = opaqueSize == 0 ? 0 : block.opaque.take(opaqueSize);
    if (at < 0) return null;
    int wetAt = 0;
    if (waterSize > 0) {
      if (block.water == null) block.water = page(WATER_VERTICES);
      wetAt = block.water.take(waterSize);
      if (wetAt < 0) {
        if (opaqueSize > 0) block.opaque.give(opaqueSize, at);
        return null;
      }
    }
    write(block.opaque, at, mesh, 0, quads - water);
    if (water > 0) write(Objects.requireNonNull(block.water), wetAt, mesh, quads - water, water);
    block.tiles++;
    block.minX = Math.min(block.minX, bounds.minX());
    block.maxX = Math.max(block.maxX, bounds.maxX());
    block.minZ = Math.min(block.minZ, bounds.minZ());
    block.maxZ = Math.max(block.maxZ, bounds.maxZ());
    block.minY = Math.min(block.minY, bounds.minY());
    block.maxY = Math.max(block.maxY, bounds.maxY());
    return new Slot(block, at, opaqueSize, wetAt, waterSize);
  }

  /// The bytes of vertices sent to the graphics card for skins added so far: each skin's own, and
  /// with them everything a buffer held when it grew to take one, which is written again and can be
  /// many times the skin. The scene counts the difference across an [#add] against what a frame may
  /// send.
  long sentBytes() {
    return sentBytes;
  }

  /// Zeroes the room of a skin that is gone, so its quads are drawn as nothing, and gives it back.
  void remove(Slot slot) {
    if (slot.opaqueSize > 0) {
      var page = Objects.requireNonNull(slot.block.opaque);
      zero(page, slot.opaque, slot.opaqueSize);
      page.give(slot.opaqueSize, slot.opaque);
    }
    if (slot.waterSize > 0) {
      var page = Objects.requireNonNull(slot.block.water);
      zero(page, slot.water, slot.waterSize);
      page.give(slot.waterSize, slot.water);
    }
    slot.block.tiles--;
  }

  /// Draws the opaque quads of the blocks in view, nearest first, or their water, farthest first.
  ///
  /// @return the quads sent to the GPU, which include the room of tiles that are gone
  long draw(boolean translucent, Frustum view, double[] eye) {
    if (!counted) return 0;
    var visible = new ArrayList<Block>();
    for (var block : blocks.values()) {
      if (block.tiles <= 0) continue;
      if (translucent ? block.water == null : block.opaque == null) continue;
      if (!view.sees(block.minX, block.minY, block.minZ, block.maxX, block.maxY, block.maxZ))
        continue;
      visible.add(block);
    }
    if (visible.isEmpty()) return 0;
    Comparator<Block> byDistance =
        Comparator.comparingDouble(block ->
            Math.pow((block.minX + block.maxX) / 2.0 - eye[0], 2)
                + Math.pow((block.minZ + block.maxZ) / 2.0 - eye[2], 2));
    visible.sort(translucent ? byDistance.reversed() : byDistance);
    glUniform3f(origin, originX, 0, originZ);
    long drawn = 0;
    for (var block : visible) {
      var page = translucent ? block.water : block.opaque;
      if (page == null || page.next == 0) continue;
      int quads = page.next / 4;
      glBindVertexArray(page.array);
      glDrawElements(GL_TRIANGLES, quads * 6, GL_UNSIGNED_INT, 0L);
      drawn += quads;
    }
    return drawn;
  }

  /// Counts positions from the next skin's corner, which is allowed only while there are none.
  void forgetOrigin() {
    if (isEmpty()) counted = false;
  }

  boolean isEmpty() {
    return blocks.values().stream().allMatch(block -> block.tiles <= 0);
  }

  /// Deletes every GL object.
  void release() {
    for (var block : blocks.values()) {
      for (var page : new Page[] {block.opaque, block.water}) {
        if (page == null) continue;
        deleteVertexArray(page.array);
        if (page.buffer != 0) deleteBuffer(page.buffer);
      }
    }
    blocks.clear();
    if (indices != 0) deleteBuffer(indices);
    indices = 0;
    indexedQuads = 0;
    counted = false;
  }

  private static int size(int vertices) {
    return (vertices + CLASS - 1) / CLASS * CLASS;
  }

  private Page page(int vertices) {
    ensureIndices(vertices / 4);
    int array = newVertexArray();
    glBindVertexArray(array);
    glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, indices);
    return new Page(array, vertices);
  }

  /// The bytes of the buffers on the graphics card.
  long bytes() {
    long bytes = 0;
    for (var block : blocks.values())
      for (var page : new Page[] {block.opaque, block.water})
        if (page != null) bytes += (long) page.capacity * VERTEX_BYTES;
    return bytes;
  }

  /// One index buffer for every page: quad n is vertices 4n to 4n+3, as triangles (0,1,2) and
  /// (0,2,3). It is made once, for the largest page.
  private void ensureIndices(int quads) {
    if (quads <= indexedQuads) return;
    var data = allocInts(quads * 6);
    try {
      for (int quad = 0; quad < quads; quad++) {
        int vertex = quad * 4;
        data.put(vertex).put(vertex + 1).put(vertex + 2);
        data.put(vertex).put(vertex + 2).put(vertex + 3);
      }
      data.flip();
      if (indices == 0) indices = newBuffer();
      glBindBuffer(GL_COPY_WRITE_BUFFER, indices);
      glBufferData(GL_COPY_WRITE_BUFFER, data, GL_STATIC_DRAW);
    } finally {
      free(data);
    }
    indexedQuads = quads;
  }

  private void write(Page page, int at, TileMesh mesh, int firstQuad, int quads) {
    if (quads == 0) return;
    ByteBuffer out = alloc(quads * 4 * VERTEX_BYTES).order(ByteOrder.LITTLE_ENDIAN);
    try {
      fill(out, mesh, firstQuad, quads);
      out.flip();
      glBindBuffer(GL_ARRAY_BUFFER, page.buffer);
      glBufferSubData(GL_ARRAY_BUFFER, (long) at * VERTEX_BYTES, out);
      sentBytes += out.remaining();
    } finally {
      free(out);
    }
    page.pieces.put(at, new Piece(holding.apply(mesh), firstQuad, quads));
  }

  /// Puts `quads` of a mesh's quads into `out` as the vertices of this arena.
  private void fill(ByteBuffer out, TileMesh mesh, int firstQuad, int quads) {
    var source = mesh.vertices().duplicate().order(ByteOrder.LITTLE_ENDIAN);
    int start = source.position() + firstQuad * 4 * TileMesh.VERTEX_BYTES;
    // The origin of the tile counted from the arena's, in sixty-fourths of a block.
    float shiftX = (float) ((mesh.bounds().ox() - originX) * VertexLayout.UNITS);
    float shiftZ = (float) ((mesh.bounds().oz() - originZ) * VertexLayout.UNITS);
    for (int v = 0; v < quads * 4; v++) {
      int from = start + v * TileMesh.VERTEX_BYTES;
      out.putFloat(source.getShort(from) + shiftX);
      out.putFloat(source.getShort(from + 2));
      out.putFloat(source.getShort(from + 4) + shiftZ);
      // The tint, the texture coordinates and the flags are as they were.
      out.putInt(source.getInt(from + 12));
      out.putInt(source.getInt(from + 6));
      out.putShort(source.getShort(from + 10));
      out.putShort((short) 0);
    }
  }

  private static void zero(Page page, int at, int vertices) {
    var zeros = calloc(vertices * VERTEX_BYTES);
    try {
      glBindBuffer(GL_ARRAY_BUFFER, page.buffer);
      glBufferSubData(GL_ARRAY_BUFFER, (long) at * VERTEX_BYTES, zeros);
    } finally {
      free(zeros);
    }
  }
}
