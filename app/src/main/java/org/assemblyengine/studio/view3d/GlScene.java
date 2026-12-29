package org.assemblyengine.studio.view3d;

import static org.assemblyengine.studio.view3d.NativeResources.allocInts;
import static org.assemblyengine.studio.view3d.NativeResources.deleteBuffer;
import static org.assemblyengine.studio.view3d.NativeResources.deleteProgram;
import static org.assemblyengine.studio.view3d.NativeResources.deleteQuery;
import static org.assemblyengine.studio.view3d.NativeResources.deleteShader;
import static org.assemblyengine.studio.view3d.NativeResources.deleteTexture;
import static org.assemblyengine.studio.view3d.NativeResources.deleteVertexArray;
import static org.assemblyengine.studio.view3d.NativeResources.newBuffer;
import static org.assemblyengine.studio.view3d.NativeResources.newProgram;
import static org.assemblyengine.studio.view3d.NativeResources.newQuery;
import static org.assemblyengine.studio.view3d.NativeResources.newShader;
import static org.assemblyengine.studio.view3d.NativeResources.newTexture;
import static org.assemblyengine.studio.view3d.NativeResources.newVertexArray;
import static org.lwjgl.opengl.GL11C.GL_BLEND;
import static org.lwjgl.opengl.GL11C.GL_CULL_FACE;
import static org.lwjgl.opengl.GL11C.GL_DEPTH_TEST;
import static org.lwjgl.opengl.GL11C.GL_GREATER;
import static org.lwjgl.opengl.GL11C.GL_LEQUAL;
import static org.lwjgl.opengl.GL11C.GL_LESS;
import static org.lwjgl.opengl.GL11C.GL_NEAREST;
import static org.lwjgl.opengl.GL11C.GL_ONE_MINUS_SRC_ALPHA;
import static org.lwjgl.opengl.GL11C.GL_POLYGON_OFFSET_FILL;
import static org.lwjgl.opengl.GL11C.GL_RGBA;
import static org.lwjgl.opengl.GL11C.GL_RGBA8;
import static org.lwjgl.opengl.GL11C.GL_SCISSOR_TEST;
import static org.lwjgl.opengl.GL11C.GL_SHORT;
import static org.lwjgl.opengl.GL11C.GL_SRC_ALPHA;
import static org.lwjgl.opengl.GL11C.GL_TEXTURE_2D;
import static org.lwjgl.opengl.GL11C.GL_TEXTURE_MAG_FILTER;
import static org.lwjgl.opengl.GL11C.GL_TEXTURE_MIN_FILTER;
import static org.lwjgl.opengl.GL11C.GL_TEXTURE_WRAP_S;
import static org.lwjgl.opengl.GL11C.GL_TEXTURE_WRAP_T;
import static org.lwjgl.opengl.GL11C.GL_TRIANGLES;
import static org.lwjgl.opengl.GL11C.GL_UNPACK_ALIGNMENT;
import static org.lwjgl.opengl.GL11C.GL_UNSIGNED_BYTE;
import static org.lwjgl.opengl.GL11C.GL_UNSIGNED_INT;
import static org.lwjgl.opengl.GL11C.GL_UNSIGNED_SHORT;
import static org.lwjgl.opengl.GL11C.GL_VIEWPORT;
import static org.lwjgl.opengl.GL11C.glGetIntegerv;
import static org.lwjgl.opengl.GL11C.glScissor;
import static org.lwjgl.opengl.GL13C.GL_TEXTURE0;
import static org.lwjgl.opengl.GL13C.glActiveTexture;
import static org.lwjgl.opengl.GL15C.GL_ARRAY_BUFFER;
import static org.lwjgl.opengl.GL15C.GL_CLAMP_TO_EDGE;
import static org.lwjgl.opengl.GL15C.GL_DYNAMIC_DRAW;
import static org.lwjgl.opengl.GL15C.GL_ELEMENT_ARRAY_BUFFER;
import static org.lwjgl.opengl.GL15C.GL_QUERY_RESULT;
import static org.lwjgl.opengl.GL15C.GL_QUERY_RESULT_AVAILABLE;
import static org.lwjgl.opengl.GL15C.GL_STATIC_DRAW;
import static org.lwjgl.opengl.GL20C.GL_COMPILE_STATUS;
import static org.lwjgl.opengl.GL20C.GL_FRAGMENT_SHADER;
import static org.lwjgl.opengl.GL20C.GL_LINK_STATUS;
import static org.lwjgl.opengl.GL20C.GL_VERTEX_SHADER;
import static org.lwjgl.opengl.GL30C.glAttachShader;
import static org.lwjgl.opengl.GL30C.glBeginQuery;
import static org.lwjgl.opengl.GL30C.glBindBuffer;
import static org.lwjgl.opengl.GL30C.glBindTexture;
import static org.lwjgl.opengl.GL30C.glBindVertexArray;
import static org.lwjgl.opengl.GL30C.glBlendFunc;
import static org.lwjgl.opengl.GL30C.glBufferData;
import static org.lwjgl.opengl.GL30C.glBufferSubData;
import static org.lwjgl.opengl.GL30C.glColorMask;
import static org.lwjgl.opengl.GL30C.glCompileShader;
import static org.lwjgl.opengl.GL30C.glDepthFunc;
import static org.lwjgl.opengl.GL30C.glDepthMask;
import static org.lwjgl.opengl.GL30C.glDepthRange;
import static org.lwjgl.opengl.GL30C.glDisable;
import static org.lwjgl.opengl.GL30C.glDrawElements;
import static org.lwjgl.opengl.GL30C.glEnable;
import static org.lwjgl.opengl.GL30C.glEnableVertexAttribArray;
import static org.lwjgl.opengl.GL30C.glEndQuery;
import static org.lwjgl.opengl.GL30C.glGetProgramInfoLog;
import static org.lwjgl.opengl.GL30C.glGetProgrami;
import static org.lwjgl.opengl.GL30C.glGetQueryObjecti;
import static org.lwjgl.opengl.GL30C.glGetShaderInfoLog;
import static org.lwjgl.opengl.GL30C.glGetShaderi;
import static org.lwjgl.opengl.GL30C.glGetUniformLocation;
import static org.lwjgl.opengl.GL30C.glLinkProgram;
import static org.lwjgl.opengl.GL30C.glPixelStorei;
import static org.lwjgl.opengl.GL30C.glPolygonOffset;
import static org.lwjgl.opengl.GL30C.glShaderSource;
import static org.lwjgl.opengl.GL30C.glTexImage2D;
import static org.lwjgl.opengl.GL30C.glTexParameteri;
import static org.lwjgl.opengl.GL30C.glTexSubImage2D;
import static org.lwjgl.opengl.GL30C.glUniform1f;
import static org.lwjgl.opengl.GL30C.glUniform1i;
import static org.lwjgl.opengl.GL30C.glUniform2f;
import static org.lwjgl.opengl.GL30C.glUniform3f;
import static org.lwjgl.opengl.GL30C.glUniform3fv;
import static org.lwjgl.opengl.GL30C.glUniform4f;
import static org.lwjgl.opengl.GL30C.glUniformMatrix4fv;
import static org.lwjgl.opengl.GL30C.glUseProgram;
import static org.lwjgl.opengl.GL30C.glVertexAttribIPointer;
import static org.lwjgl.opengl.GL30C.glVertexAttribPointer;
import static org.lwjgl.opengl.GL31C.GL_COPY_WRITE_BUFFER;
import static org.lwjgl.opengl.GL33C.glGetQueryObjectui64;

import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.DoublePredicate;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;

/// Owns a scene's OpenGL resources on the render thread, with the context current.
///
/// Draws the opaque world and design first, then their translucent geometry. A depth offset keeps
/// the design visible where it coincides with a world block. Plan cells, highlights, finding
/// markers and annotations follow without writing depth. Findings draw faintly behind terrain and
/// at full opacity where visible. Annotations can bypass the depth test.
///
/// Water blends over the opaque scene while testing depth without writing it. Standalone
/// translucent tiles draw farthest first within each layer, using tile centers for tile order and
/// quad centers for quad order. This approximation can blend intersecting quads or quads at
/// adjacent tile edges out of order. Large meshes above [#SORT_LIMIT] keep file order. Shared world
/// skins draw before standalone water and are sorted in groups by [SkinArena].
final class GlScene {
  /// Which pass draws a tile.
  private enum Pass {
    WORLD,
    DESIGN,
    BEFORE,
    AFTER,
    BEFORE_MARKS,
    AFTER_MARKS,
    PLAN,
    HIGHLIGHT,
    FINDING,
    ANNOTATION;

    boolean budgeted() {
      return this == WORLD || isBlocks();
    }

    /// Whether the pass draws blocks over the world, and not marks.
    boolean isBlocks() {
      return this == DESIGN || this == BEFORE || this == AFTER;
    }
  }

  private record TileUpload(Pass pass, TileMesh mesh) {}

  /// A tile's GPU resources.
  ///
  /// A weak reference lets sync compare mesh identity without retaining the source's direct vertex
  /// buffer after eviction from the cache. The mesh can so be gone while the tile is still drawn,
  /// and what a draw needs of it is kept here.
  ///
  /// @param arena the slot for a shared world skin, or null for a standalone tile
  /// @param array the vertex array for a standalone tile's opaque quads, or zero for a shared skin
  /// @param translucent the standalone translucent draw state, or null if unused
  /// @param marksChange whether the tile marks a change, and is left out without the highlight
  private record GpuTile(
      WeakReference<TileMesh> mesh,
      Bounds bounds,
      int quadCount,
      int translucentQuads,
      int array,
      int buffer,
      Pass pass,
      @Nullable Translucent translucent,
      SkinArena.@Nullable Slot arena,
      boolean marksChange) {
    @Nullable TileMesh source() {
      return mesh.get();
    }

    /// Whether the tile is a skin kept in the shared buffers of [SkinArena], and not in a buffer of
    /// its own.
    boolean inArena() {
      return arena != null;
    }
  }

  /// A tile's translucent quads, drawn through an index buffer of their own that is re-sorted from
  /// the camera. Its vertex array shares the tile's vertex buffer, so nothing is uploaded twice.
  private static final class Translucent {
    final int array;
    final int indices;
    final int count;
    // The center of each quad, as x, y, z in blocks with x and z from the tile origin.
    final float[] centers;
    // Where the camera was when the indices were last sorted, in blocks.
    double sortedX = Double.NaN;
    double sortedY;
    double sortedZ;

    Translucent(int array, int indices, float[] centers) {
      this.array = array;
      this.indices = indices;
      this.count = centers.length / 3;
      this.centers = centers;
    }
  }

  /// Maximum translucent quads to sort in a standalone tile. A sea surface takes about 4,000 quads.
  /// Beyond this limit, keep file order to bound the cost of sorting dense meshes.
  static final int SORT_LIMIT = 1 << 16;

  /// The farthest a tile's middle may be from the eye, in blocks on the ground, for its water to be
  /// sorted again as the camera moves.
  private static final double SORT_RANGE = 4 * TilePlan.TILE_BLOCKS;

  /// Minimum movement along any axis, in blocks, before sorting a tile again. Small movements
  /// mostly affect quads at similar distances.
  private static final double SORT_STEP = 1.5;

  /// Vertex upload threshold for world and design tiles in one [#sync]. Large uploads can stall
  /// frame readback. Check the threshold between uploads so an individual piece or shared skin can
  /// exceed it.
  static final long UPLOAD_BYTES_PER_SYNC = 1536L * 1024;

  /// A second upload threshold, in nanoseconds. Byte count alone can miss a slow driver. In one
  /// measurement, a 6 MiB tile took 12 ms to upload and a 1 MiB tile took about 1 ms.
  static final long UPLOAD_NANOS_PER_SYNC = 2_000_000;

  /// The most of one tile sent in one piece. A larger tile is sent in pieces over several frames,
  /// into a buffer made whole when the first piece goes, and is drawn when the last is in.
  static final int UPLOAD_PIECE_BYTES = 256 * 1024;

  /// Maximum retired tiles to free per sync. A camera move can retire many at once, and releasing
  /// their GPU resources can stall the frame.
  static final int FREES_PER_SYNC = 6;

  /// Maximum tiles sorted per frame. Other tiles reuse their existing indices or wait for a first
  /// sort if they have none.
  static final int SORTS_PER_FRAME = 6;

  /// Time threshold for translucent sorts, in nanoseconds. The first eligible sort can start after
  /// the threshold, so a frame with a backlog still makes progress.
  static final long SORT_NANOS_PER_FRAME = 1_500_000;

  /// The count of marks and swatches, which the shader has a color for each of: 1 to 5 are the
  /// design's, [HighlightMesh#SELECTED] is the highlight, and the rest are the layers' swatches.
  /// See [MarkStyle].
  static final int MARKS = MarkStyle.TOKENS.size() + 1;

  // The atlas has unit 0 and HiddenCellTable has 1 and 2. Samplers of different kinds may not share
  // a unit, even unread.
  private static final int FAR_UNIT = 3;

  // The logical pixels over which an element's dimming fades in from its edge.
  private static final float EDGE_PIXELS = 14;

  /// How much of a finding marker's opacity shows where something in front of it hides it.
  private static final float HIDDEN_OPACITY = 0.35f;

  private boolean annotationsThroughTerrain;

  // Whether a comparison is drawn, and whether its Before is the world as it stands.
  private boolean comparing;
  private boolean worldIsBefore;
  // The share of the frame's width, from the left, that shows Before.
  private double split;
  private boolean highlighted;
  private int width;
  private int height;

  // The shader converts positions from 1/64-block units to blocks before adding uOrigin.
  // Terrain shifts only x and z. Annotations also shift y because their anchors are tile-local
  // along all three axes.
  // Annotations reuse UVs for signed logical-pixel offsets. Multiplying the offsets by clip w
  // before perspective division keeps the pin the same size at any camera distance.
  private static final String VERTEX_SHADER =
      """
      #version 410 core
      layout(location = 0) in vec3 aPosition;
      layout(location = 1) in vec2 aUv;
      layout(location = 2) in uint aFlags;
      layout(location = 3) in vec4 aTint;
      uniform mat4 uViewProjection;
      uniform vec3 uOrigin;
      uniform bool uAnnotation;
      uniform vec2 uAnnotationPixels;
      out vec3 vWorld;
      out vec3 vLocal;
      // Centroid, because the frame is multisampled: a pixel on a face's edge is shaded at a point
      // inside the face, where the pixel's center would read the atlas past the face's own texture.
      centroid out vec2 vUv;
      flat out uint vFlags;
      // Flat, because a quad's corners share one tint, and blending it across a face can round a
      // channel off 1.0, which the missing-model magenta is compared with exactly.
      flat out vec4 vTint;
      void main() {
        vec3 local = aPosition / 64.0;
        vec3 world = local + uOrigin;
        vWorld = world;
        vLocal = local;
        vUv = aUv;
        vFlags = aFlags;
        vTint = aTint;
        gl_Position = uViewProjection * vec4(world, 1.0);
        if (uAnnotation) {
          vec2 pixels = aUv * 65535.0 - 32768.0;
          gl_Position.xy += pixels * uAnnotationPixels * gl_Position.w;
        }
      }
      """;

  private static final String FRAGMENT_SHADER =
      """
      #version 410 core
      in vec3 vWorld;
      // The position within the tile. It stays small whatever the tile's place in the world, so
      // its screen derivatives keep their precision where those of vWorld, a large float, vanish.
      in vec3 vLocal;
      centroid in vec2 vUv;
      flat in uint vFlags;
      flat in vec4 vTint;
      uniform vec3 uOrigin;
      uniform sampler2D uAtlas;
      // The box that is not drawn, from its low corner to its high one, in blocks.
      uniform vec3 uCutLow;
      uniform vec3 uCutHigh;
      // The color of each mark, by mark. Mark 0 is not used.
      uniform vec3 uMark[16];
      // Scales a layer quad's opacity, to draw a finding marker faintly where it is hidden.
      uniform float uGhost;
      // Which part of the world a draw is of: 0 the whole of it, 1 what see-through leaves opaque,
      // 2 what it dims, 3 the translucent quads. What it dims is what lies in the sphere, or, with
      // uElement set, what is nearer than the far side of the element's grown cells at its pixel.
      uniform int uSeePass;
      uniform vec4 uSee;
      uniform bool uElement;
      uniform sampler2D uFar;
      // The most pixels over which the element's dimming fades in from its edge, and how many the
      // margin around its cells covers one block from the eye.
      uniform float uSoft;
      uniform float uMargin;
      // Distance fog toward the canvas: the eye, the canvas color, and where the fog begins, where
      // it is thickest and how thick it gets there. A thickness of zero turns it off.
      uniform vec3 uEye;
      uniform vec3 uFogColor;
      uniform vec3 uFog;
      // The cells of the world a comparison draws itself, from the pixel column uHideFrom on: a
      // hash table of bricks and their bits, laid out by HiddenCells. No slots hides nothing.
      uniform isamplerBuffer uHiddenTable;
      uniform usamplerBuffer uHiddenBits;
      uniform int uHiddenSlots;
      uniform ivec3 uHiddenLow;
      uniform ivec3 uHiddenHigh;
      uniform float uHideFrom;
      // Whether the world's cells that are not in that table are faded.
      uniform int uFade;
      out vec4 color;

      // How far a marked cell is pulled toward its mark's color, by mark: written, in place, held
      // out, cleared, conflict.
      // A cell the design writes, or already has in place, looks like the block it is.
      const float STRENGTH[6] = float[6](0.0, 0.0, 0.0, 0.45, 0.6, 0.85);
      // The share of the highlight's color over what lies under it.
      const float SELECTED_ALPHA = 0.45;
      // The opacity of the world see-through dims. In the sphere it rises to full at the edge, so
      // the sphere does not end in a hard rim.
      const float SEE_ALPHA = 0.3;
      // The opacity of water that has no texture, which is a flat color. It is the alpha of the
      // game's water texture, 160 of 255.
      const float FLAT_TRANSLUCENT_ALPHA = 0.63;
      // How much of its color and how much of its contrast a faded cell loses.
      const float FADE_GREY = 0.5;
      const float FADE_CANVAS = 0.2;
      // The way each face of a see-through box looks out, by the tint alpha HighlightMesh gives
      // it: up, down, north, south, west and east. Any other alpha is a quad drawn from both sides.
      const vec3 FACE_OUT[7] = vec3[7](vec3(0.0), vec3(0.0, 1.0, 0.0), vec3(0.0, -1.0, 0.0),
          vec3(0.0, 0.0, -1.0), vec3(0.0, 0.0, 1.0), vec3(-1.0, 0.0, 0.0), vec3(1.0, 0.0, 0.0));

      // Keep this in step with HiddenCells.contains.
      bool hiddenCell(ivec3 cell) {
        if (any(lessThan(cell, uHiddenLow)) || any(greaterThan(cell, uHiddenHigh))) return false;
        ivec3 brick = cell >> 3;
        ivec3 at = cell & 7;
        uint mixed = uint(brick.x * 73856093 ^ brick.y * 19349663 ^ brick.z * 83492791);
        mixed ^= mixed >> 15;
        mixed *= 0x2c1b3c6du;
        mixed ^= mixed >> 12;
        int slot = int(mixed) & (uHiddenSlots - 1);
        for (int tried = 0; tried < uHiddenSlots; tried++) {
          ivec4 entry = texelFetch(uHiddenTable, slot);
          if (entry.w < 0) return false;
          if (entry.xyz == brick) {
            int bit = at.x + 8 * at.z + 64 * at.y;
            uint word = texelFetch(uHiddenBits, entry.w * 16 + (bit >> 5)).r;
            return ((word >> uint(bit & 31)) & 1u) != 0u;
          }
          slot = (slot + 1) & (uHiddenSlots - 1);
        }
        return false;
      }

      // How many points of a disc around the pixel tell how near the element's edge it is.
      const int TAPS = 32;

      // Whether the element's far side lies beyond this fragment at `at`, in pixels.
      bool beyond(vec2 at) {
        ivec2 last = textureSize(uFar, 0) - 1;
        ivec2 pixel = clamp(ivec2(floor(at)), ivec2(0), last);
        return texelFetch(uFar, pixel, 0).r > gl_FragCoord.z;
      }

      // How far the element's dimming has come in at this fragment, from 0 at its edge to 1 a
      // softening distance inside it, so it ends without a hard rim as the sphere's does. It only
      // ever fades what is already in front of the element.
      float inward() {
        // The fade is never wider than the margin looks at the element's depth, so the element's
        // own cells are dimmed in full however small they are on screen. One less window depth is
        // nearly the near plane over the distance, which gives the far side's distance from this
        // fragment's.
        float behind = 1.0 - texelFetch(uFar, ivec2(gl_FragCoord.xy), 0).r;
        float margin = uMargin * gl_FragCoord.w * behind / (1.0 - gl_FragCoord.z);
        float soft = min(uSoft, margin);
        // Most fragments are well inside, which eight points at full reach already show.
        int covered = 0;
        for (int i = 0; i < 8; i++) {
          float angle = 0.78539816 * float(i);
          if (beyond(gl_FragCoord.xy + soft * vec2(cos(angle), sin(angle)))) covered++;
        }
        if (covered == 8) return 1.0;
        covered = 0;
        for (int i = 0; i < TAPS; i++) {
          // A golden angle spiral spreads the points evenly over the disc.
          float angle = 2.39996323 * float(i);
          float reach = soft * sqrt((float(i) + 0.5) / float(TAPS));
          if (beyond(gl_FragCoord.xy + reach * vec2(cos(angle), sin(angle)))) covered++;
        }
        // A straight edge leaves half the disc covered on it and all of it a radius inside.
        return smoothstep(0.5, 1.0, float(covered) / float(TAPS));
      }

      void main() {
        // A face belongs to the cell behind it, so the walls on the edge of a region go with the
        // cells inside it and the neighbour's faces on that same edge stay. The underside of the
        // lowest layer is the one exception: the old cutaway kept it, as a ceiling seen from below.
        // Quads wind counterclockwise from outside, so the side the fragment is seen from says which
        // way the face points: toward the eye for a front face and away from it for a back face.
        // A fragment whose world position does not vary across the quad (an annotation pin puts one
        // anchor on all four corners) or varies along one line has no face to take a side from.
        // It is cut by where it is, strictly inside the region, as the cutaway always cut it.
        // Keep this in step with CutRegion.hidesSurface, which picking uses.
        // The tests run in tile-local space, with the region moved by the tile origin (whole
        // numbers, so the subtraction is exact), because a world coordinate such as 600000 has a
        // float step of 1/16 block: the owner cell 0.01 behind a face and the screen derivatives
        // would both be lost in rounding.
        vec3 cutLow = uCutLow - uOrigin;
        vec3 cutHigh = uCutHigh - uOrigin;
        vec3 across = dFdx(vLocal);
        vec3 down = dFdy(vLocal);
        vec3 normal = cross(across, down);
        float area = length(across) * length(down);
        bool compared = false;
        if (area < 1e-20 || length(normal) < 1e-3 * area) {
          if (all(greaterThan(vLocal, cutLow)) && all(lessThan(vLocal, cutHigh))) discard;
        } else {
          vec3 facing = normalize(normal);
          if (!gl_FrontFacing) facing = -facing;
          vec3 owner = vLocal - 0.01 * facing;
          bool underside = facing.y < -0.5 && abs(vLocal.y - cutLow.y) < 0.001;
          if (all(greaterThanEqual(owner, cutLow)) && all(lessThan(owner, cutHigh)) && !underside)
            discard;
          compared = uHiddenSlots > 0 && hiddenCell(ivec3(floor(owner)) + ivec3(uOrigin));
          if (compared && gl_FragCoord.x >= uHideFrom) discard;
        }
        float see = 1.0;
        if (uSeePass != 0) {
          bool dimmed;
          float faded;
          if (uElement) {
            dimmed = beyond(gl_FragCoord.xy);
            faded = dimmed && uSeePass != 1 ? mix(1.0, SEE_ALPHA, inward()) : 1.0;
          } else {
            float d = distance(vWorld, uSee.xyz);
            dimmed = d < uSee.w;
            faded = mix(SEE_ALPHA, 1.0, smoothstep(0.6 * uSee.w, uSee.w, d));
          }
          if (uSeePass == 1 && dimmed) discard;
          if (uSeePass == 2 && !dimmed) discard;
          // The translucent quads are all drawn, and fade where see-through dims.
          if (uSeePass != 1) see = faded;
        }
        uint mark = (vFlags >> 3) & 7u;
        if (mark == 7u) {
          // A plan or finding box. Its tint holds the swatch, the opacity and whether it is hatched.
          int swatch = int(vTint.r * 255.0 + 0.5);
          // A see-through box's face is drawn from outside only. Its far faces would otherwise
          // blend under its near ones, doubling the tint and hiding which face is the top. The
          // test runs in tile-local space for the precision the cut test above keeps.
          int face = int(vTint.a * 255.0 + 0.5);
          vec3 outward = FACE_OUT[clamp(face, 0, 6)];
          if (face >= 1 && face <= 6 && dot(outward, (uEye - uOrigin) - vLocal) <= 0.0) discard;
          float alpha = vTint.g * uGhost;
          if (vTint.b > 0.5 && fract((vWorld.x + vWorld.y + vWorld.z) * 2.0) >= 0.5) alpha *= 0.2;
          color = vec4(uMark[swatch], alpha);
          return;
        }
        if (mark == 6u) {
          color = vec4(uMark[6], SELECTED_ALPHA);
          return;
        }
        vec3 rgb;
        // A translucent quad is blended with the texture's own alpha, where an opaque one is cut at
        // half.
        bool translucent = (vFlags & 64u) != 0u;
        float opacity = 1.0;
        if ((vFlags & 128u) != 0u) {
          // The floor under a tile, seen through the mouth of a cave: the theme's dark.
          rgb = uMark[12];
        } else if ((vFlags & 4u) != 0u) {
          // Missing-model magenta is neutral in Studio, using the text-muted token.
          // Real flat material tints and textured colors keep the engine's values.
          rgb = vTint.r == 1.0 && vTint.g == 0.0 && vTint.b == 1.0 ? uMark[10] : vTint.rgb;
          if (translucent) opacity = FLAT_TRANSLUCENT_ALPHA;
        } else {
          vec4 texel = texture(uAtlas, vUv);
          if (translucent) opacity = texel.a;
          else if (texel.a < 0.5) discard;
          rgb = texel.rgb;
          if ((vFlags & 2u) != 0u) rgb *= vTint.rgb;
        }
        if (mark >= 3u && mark <= 5u) {
          float strength = STRENGTH[mark];
          // Cells held out and cleared are hatched, so they do not read as cells that are built.
          float hatch = fract((vWorld.x + vWorld.y + vWorld.z) * 2.0);
          if (mark == 3u) strength = hatch < 0.5 ? 0.8 : 0.3;
          if (mark == 4u) strength = hatch < 0.5 ? 0.95 : 0.55;
          rgb = mix(rgb, uMark[mark], strength);
        }
        if ((vFlags & 1u) != 0u) rgb *= float((vFlags >> 8) & 255u) / 255.0;
        if (uFade != 0 && !compared) {
          rgb = mix(rgb, vec3(dot(rgb, vec3(0.2126, 0.7152, 0.0722))), FADE_GREY);
          rgb = mix(rgb, uFogColor, FADE_CANVAS);
        }
        // Far cells sink toward the canvas so the near ones read in front of them. A marked cell
        // keeps its color whatever its distance, since the color is what it says, and so does the
        // floor under a tile, which is one dark in every theme.
        if (mark <= 2u && (vFlags & 128u) == 0u && uFog.z > 0.0) {
          // A cell fogged into the canvas's own color would read as a hole in the world, and so
          // would an edge pixel the multisample resolve averages from it and the canvas. So the
          // fog stops while the cell still differs from the canvas by six levels in some channel,
          // which keeps even a pixel a quarter covered a level and a half off the canvas.
          float gap = max(max(abs(rgb.r - uFogColor.r), abs(rgb.g - uFogColor.g)),
              abs(rgb.b - uFogColor.b));
          float most = clamp(1.0 - (6.0 / 255.0) / max(gap, 1e-6), 0.0, uFog.z);
          rgb = mix(rgb, uFogColor, most * smoothstep(uFog.x, uFog.y, distance(vWorld, uEye)));
        }
        color = vec4(rgb, see * opacity);
      }
      """;

  private final int program;
  private final int viewProjection;
  private final int origin;
  private final int atlasSampler;
  private final int cutLowUniform;
  private final int cutHighUniform;
  // The corners of the region left out of the frame being drawn, which the tile skips read.
  private float[] cutLow = CutRegion.noLowCorner();
  private float[] cutHigh = CutRegion.noHighCorner();
  private final int markColors;
  private final int ghost;
  private final int seeSphere;
  private final int seePass;
  private final int seeElement;
  private final int farSampler;
  private final int softUniform;
  private final int marginUniform;
  // Made for the first frame that sees through to an element, so a view that never does pays
  // nothing for it.
  private @Nullable SeeThroughDepth farDepth;
  private final int annotation;
  private final int annotationPixels;
  private final int eyeUniform;
  private final int fogColorUniform;
  private final int fogUniform;
  private final int fadeUniform;
  private final HiddenCellTable hidden;
  private final GroundGrid grid;
  private final Backdrop backdrop;

  /// How thick the fog gets at its far end, as a share of the canvas color.
  private static final float FOG_THICKEST = 0.5f;

  /// The nearest the fog begins and the least depth it thickens over, in blocks, so a camera close
  /// to its target, as a walking one is, does not drown the cells a few blocks off.
  private static final double FOG_MIN_START = 12;

  private static final double FOG_MIN_DEPTH = 64;

  /// The depth water marks its pixels with before a grid drawn behind the scene: a few steps of a
  /// 24-bit depth buffer short of the far plane, which the grid's fragments lie on.
  private static final double WATER_MARK = 1 - 1.0 / (1 << 21);

  /// What surrounds the scene: the canvas the far cells fade toward and the ground grid's place.
  ///
  /// @param canvasRgb the canvas color, each channel from 0 to 1, or null for no fog
  /// @param target the point the camera orbits, in blocks
  /// @param distance the camera's distance from its target, in blocks
  /// @param gridWeight how strongly to draw the ground grid, from 0 for none to 1
  record Stage(float @Nullable [] canvasRgb, double[] target, double distance, float gridWeight) {
    /// The scene alone, with no fog and no grid, in the exact colors of its cells.
    static final Stage NONE = new Stage(null, new double[3], 0, 0);
  }

  /// Where the time and the work of the last frame went, for the timing seam. The CPU times are of
  /// this frame's calls. The GPU times are of a frame or two before, since a query's answer is not
  /// asked for until the GPU is done with it.
  static final class Stats {
    long atlasNanos;
    long uploadNanos;
    long freeNanos;
    long sortNanos;
    long uploadBytes;
    int uploads;
    int frees;
    int sorts;
    int tilesDrawn;
    long opaqueQuads;
    long translucentQuads;
    long gpuOpaqueNanos;
    long gpuTranslucentNanos;
    // The bytes of the buffers the skins share, as they stand and not of this frame alone.
    long skinBufferBytes;

    void reset() {
      atlasNanos = 0;
      uploadNanos = 0;
      freeNanos = 0;
      sortNanos = 0;
      uploadBytes = 0;
      uploads = 0;
      frees = 0;
      sorts = 0;
      tilesDrawn = 0;
      opaqueQuads = 0;
      translucentQuads = 0;
    }
  }

  final Stats stats = new Stats();

  // GL_TIME_ELAPSED queries, for the opaque draws and the translucent ones, in two sets so that the
  // answer of one is read while the other is being timed.
  private static final int TIME_ELAPSED = 0x88BF;
  private final int[] timers = new int[4];
  private final boolean[] timed = new boolean[2];
  private int timerSet;

  private final Map<String, GpuTile> tiles = new HashMap<>();
  private final int atlasTexture;
  private @Nullable String atlasFingerprint;
  // What the atlas texture holds, to send a grown atlas as the rows that changed.
  private @Nullable String atlasLineage;
  private int atlasSettled;
  private int atlasWidth;
  private int atlasHeight;
  // What the camera sees, set at the start of each draw, for leaving out tiles outside it.
  private @Nullable Frustum frustum;
  private List<GpuTile> nearToFar = List.of();
  private int sortsLeft;
  // Whether the last draw left out a tile's water because its first sort found no room.
  private boolean waterWaiting;
  private long sortUntil;
  private int indexBuffer;
  private int indexedQuads;

  GlScene() {
    program = link(VERTEX_SHADER, FRAGMENT_SHADER);
    for (int i = 0; i < timers.length; i++) timers[i] = newQuery();
    viewProjection = glGetUniformLocation(program, "uViewProjection");
    origin = glGetUniformLocation(program, "uOrigin");
    atlasSampler = glGetUniformLocation(program, "uAtlas");
    cutLowUniform = glGetUniformLocation(program, "uCutLow");
    cutHighUniform = glGetUniformLocation(program, "uCutHigh");
    markColors = glGetUniformLocation(program, "uMark");
    ghost = glGetUniformLocation(program, "uGhost");
    seeSphere = glGetUniformLocation(program, "uSee");
    seePass = glGetUniformLocation(program, "uSeePass");
    seeElement = glGetUniformLocation(program, "uElement");
    farSampler = glGetUniformLocation(program, "uFar");
    softUniform = glGetUniformLocation(program, "uSoft");
    marginUniform = glGetUniformLocation(program, "uMargin");
    annotation = glGetUniformLocation(program, "uAnnotation");
    annotationPixels = glGetUniformLocation(program, "uAnnotationPixels");
    eyeUniform = glGetUniformLocation(program, "uEye");
    fogColorUniform = glGetUniformLocation(program, "uFogColor");
    fogUniform = glGetUniformLocation(program, "uFog");
    fadeUniform = glGetUniformLocation(program, "uFade");
    hidden = new HiddenCellTable(program);
    grid = new GroundGrid();
    backdrop = new Backdrop();
    skins = new SkinArena(origin);
    atlasTexture = createAtlasTexture();
  }

  static int link(String vertexSource, String fragmentSource) {
    int vertex = compile(GL_VERTEX_SHADER, vertexSource);
    int fragment = compile(GL_FRAGMENT_SHADER, fragmentSource);
    int program = newProgram();
    glAttachShader(program, vertex);
    glAttachShader(program, fragment);
    glLinkProgram(program);
    deleteShader(vertex);
    deleteShader(fragment);
    if (glGetProgrami(program, GL_LINK_STATUS) == 0) {
      String log = glGetProgramInfoLog(program);
      deleteProgram(program);
      throw new IllegalStateException("OpenGL program link failed:\n" + log);
    }
    return program;
  }

  private static int compile(int type, String source) {
    int shader = newShader(type);
    glShaderSource(shader, source);
    glCompileShader(shader);
    if (glGetShaderi(shader, GL_COMPILE_STATUS) == 0) {
      String log = glGetShaderInfoLog(shader);
      deleteShader(shader);
      String stage = type == GL_VERTEX_SHADER ? "vertex" : "fragment";
      throw new IllegalStateException("OpenGL " + stage + " shader compilation failed:\n" + log);
    }
    return shader;
  }

  /// Updates the atlas by fingerprint and considers tile uploads in pass and source order. World
  /// and design tiles share an upload budget. A replaced mesh stays drawable under its key until
  /// the replacement finishes. Removed tiles leave the draw map immediately, but shared skins can
  /// still draw until the retirement queue releases their arena slots.
  ///
  /// @return whether more uploads or deletions need another sync
  boolean sync(
      @Nullable TextureAtlas atlas,
      List<TileMesh> world,
      List<TileMesh> design,
      List<TileMesh> plan,
      List<TileMesh> highlight,
      List<TileMesh> findings,
      List<TileMesh> annotations,
      boolean throughTerrain) {
    return sync(
        atlas,
        world,
        design,
        plan,
        highlight,
        findings,
        annotations,
        throughTerrain,
        SceneComparison.NONE);
  }

  /// As above, with a comparison to draw over the world. Its cells are hidden from the world once
  /// every block that takes their place is in, so a changed cell is never drawn as a hole.
  boolean sync(
      @Nullable TextureAtlas atlas,
      List<TileMesh> world,
      List<TileMesh> design,
      List<TileMesh> plan,
      List<TileMesh> highlight,
      List<TileMesh> findings,
      List<TileMesh> annotations,
      boolean throughTerrain,
      SceneComparison comparison) {
    annotationsThroughTerrain = throughTerrain;
    syncAtlas(atlas);
    var wanted = wantedTiles(world, design, plan, highlight, findings, annotations, comparison);
    retireMissingTiles(wanted);

    long begun = System.nanoTime();
    boolean waiting = uploadTiles(wanted, begun + UPLOAD_NANOS_PER_SYNC);
    stats.uploadNanos += System.nanoTime() - begun;
    boolean ready = drawable(wanted);
    comparing = ready && comparison != SceneComparison.NONE;
    hidden.show(comparing ? comparison.hidden() : HiddenCells.NONE);
    worldIsBefore = comparison.worldIsBefore();
    freeRetiredTiles();
    return waiting || !toFree.isEmpty();
  }

  private void syncAtlas(@Nullable TextureAtlas atlas) {
    if (atlas == null || atlas.fingerprint().equals(atlasFingerprint)) return;
    long begun = System.nanoTime();
    uploadAtlas(atlas);
    stats.atlasNanos += System.nanoTime() - begun;
  }

  /// Whether every block of the comparison is on the GPU.
  private boolean drawable(Map<String, TileUpload> wanted) {
    for (var entry : wanted.entrySet()) {
      var pass = entry.getValue().pass();
      if ((pass == Pass.BEFORE || pass == Pass.AFTER) && !tiles.containsKey(entry.getKey()))
        return false;
    }
    return true;
  }

  private static Map<String, TileUpload> wantedTiles(
      List<TileMesh> world,
      List<TileMesh> design,
      List<TileMesh> plan,
      List<TileMesh> highlight,
      List<TileMesh> findings,
      List<TileMesh> annotations,
      SceneComparison comparison) {
    // A key is held per pass, so the same tile in two passes is two buffers.
    Map<String, TileUpload> wanted = new LinkedHashMap<>();
    for (var pass : Pass.values()) {
      var meshes =
          switch (pass) {
            case WORLD -> world;
            case DESIGN -> design;
            case BEFORE -> comparison.beforeBlocks();
            case AFTER -> comparison.afterBlocks();
            case BEFORE_MARKS -> comparison.beforeMarks();
            case AFTER_MARKS -> comparison.afterMarks();
            case PLAN -> plan;
            case HIGHLIGHT -> highlight;
            case FINDING -> findings;
            case ANNOTATION -> annotations;
          };
      for (TileMesh mesh : meshes) wanted.put(pass + ":" + mesh.key(), new TileUpload(pass, mesh));
    }
    return wanted;
  }

  private void retireMissingTiles(Map<String, TileUpload> wanted) {
    var held = tiles.entrySet().iterator();
    while (held.hasNext()) {
      var entry = held.next();
      if (!wanted.containsKey(entry.getKey())) {
        toFree.add(entry.getValue());
        held.remove();
      }
    }
    if (partial == null) return;
    var request = wanted.get(partial.key);
    if (request != null && request.mesh() == partial.mesh) return;
    freeBuffers(partial.array, partial.buffer);
    partial = null;
  }

  private boolean uploadTiles(Map<String, TileUpload> wanted, long deadline) {
    boolean waiting = false;
    boolean sent = false;
    for (var entry : wanted.entrySet()) {
      String key = entry.getKey();
      var request = entry.getValue();
      var have = tiles.get(key);
      if (have != null && have.source() == request.mesh()) continue;
      boolean budgeted = request.pass().budgeted();
      // Let the first world or design upload make progress. Overlays bypass the budget if
      // iteration reaches them.
      if (budgeted
          && sent
          && (System.nanoTime() >= deadline || stats.uploadBytes >= UPLOAD_BYTES_PER_SYNC)) {
        return true;
      }
      // Arena uploads are whole and can go ahead of a partial standalone upload.
      if (tryUploadSkin(key, request)) {
        sent = true;
        continue;
      }
      if (budgeted && partial != null && !partial.key.equals(key)) {
        waiting = true;
        continue;
      }
      if (!uploadStandalone(key, request, deadline)) return true;
      sent |= budgeted;
    }
    return waiting || partial != null;
  }

  private boolean tryUploadSkin(String key, TileUpload request) {
    var skin = request.mesh();
    if (request.pass() != Pass.WORLD || skin.detail() != TilePlan.SKIN) return false;
    long sentBefore = skins.sentBytes();
    var slot = skins.add(skin);
    // A grown arena sends its whole buffer again, which also counts against this frame's budget.
    stats.uploadBytes += skins.sentBytes() - sentBefore;
    if (slot == null) return false;
    var previous =
        tiles.put(
            key,
            new GpuTile(
                new WeakReference<>(skin),
                skin.bounds(),
                skin.quadCount(),
                skin.translucentQuads(),
                0,
                0,
                Pass.WORLD,
                null,
                slot,
                ComparedCells.marksChange(skin.key())));
    stats.uploads++;
    if (previous != null) toFree.add(previous);
    return true;
  }

  private boolean uploadStandalone(String key, TileUpload request, long deadline) {
    boolean budgeted = request.pass().budgeted();
    Partial work;
    if (budgeted) {
      if (partial == null) partial = begin(key, request.mesh(), request.pass());
      work = partial;
    } else {
      work = begin(key, request.mesh(), request.pass());
    }
    if (!send(work, budgeted ? deadline : Long.MAX_VALUE, budgeted)) return false;
    var previous = tiles.put(key, finish(work));
    if (budgeted) partial = null;
    if (previous != null) toFree.add(previous);
    return true;
  }

  // Delete after uploads and cap the work, so a wave of retired tiles does not stall one frame.
  private void freeRetiredTiles() {
    long freeBegun = System.nanoTime();
    for (int i = 0; i < FREES_PER_SYNC && !toFree.isEmpty(); i++) {
      free(toFree.poll());
      stats.frees++;
    }
    stats.freeNanos += System.nanoTime() - freeBegun;
  }

  /// A tile on its way to the GPU: its buffer is made, and `done` of its bytes are in it.
  private static final class Partial {
    final String key;
    final TileMesh mesh;
    final Pass pass;
    final int array;
    final int buffer;
    final long total;
    long done;

    Partial(String key, TileMesh mesh, Pass pass, int array, int buffer) {
      this.key = key;
      this.mesh = mesh;
      this.pass = pass;
      this.array = array;
      this.buffer = buffer;
      this.total = (long) mesh.quadCount() * 4 * TileMesh.VERTEX_BYTES;
    }
  }

  private final SkinArena skins;
  private double[] eyeNow = new double[3];
  private final java.util.ArrayDeque<GpuTile> toFree = new java.util.ArrayDeque<>();
  private @Nullable Partial partial;

  /// Makes the array and the buffer of a tile, with the room for all of it.
  private Partial begin(String key, TileMesh mesh, Pass pass) {
    ensureIndices(mesh.quadCount());
    int array = newVertexArray();
    int buffer = newBuffer();
    glBindVertexArray(array);
    glBindBuffer(GL_ARRAY_BUFFER, buffer);
    glBufferData(
        GL_ARRAY_BUFFER, (long) mesh.quadCount() * 4 * TileMesh.VERTEX_BYTES, GL_STATIC_DRAW);
    bindAttributes();
    glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, indexBuffer);
    return new Partial(key, mesh, pass, array, buffer);
  }

  /// Sends pieces of the tile until it is all in, or until `deadline`, and says whether it is. At
  /// least one piece goes, so a frame that starts late still makes progress.
  private boolean send(Partial tile, long deadline, boolean capped) {
    var vertices = tile.mesh.vertices();
    glBindBuffer(GL_ARRAY_BUFFER, tile.buffer);
    do {
      int length = (int) Math.min(UPLOAD_PIECE_BYTES, tile.total - tile.done);
      var piece = vertices.duplicate();
      piece.position(vertices.position() + (int) tile.done).limit(piece.position() + length);
      glBufferSubData(GL_ARRAY_BUFFER, tile.done, piece);
      tile.done += length;
      stats.uploadBytes += length;
    } while (tile.done < tile.total
        && System.nanoTime() < deadline
        && (!capped || stats.uploadBytes < UPLOAD_BYTES_PER_SYNC));
    return tile.done >= tile.total;
  }

  /// The tile as the GPU holds it, once the last piece is in.
  private GpuTile finish(Partial tile) {
    var mesh = tile.mesh;
    Translucent translucent = null;
    if (mesh.translucentQuads() > 0) {
      // The same vertices through indices of their own, which [#sort] fills.
      int sorted = newVertexArray();
      int indices = newBuffer();
      glBindVertexArray(sorted);
      glBindBuffer(GL_ARRAY_BUFFER, tile.buffer);
      bindAttributes();
      glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, indices);
      translucent = new Translucent(sorted, indices, centers(mesh));
    }
    stats.uploads++;
    return new GpuTile(
        new WeakReference<>(mesh),
        mesh.bounds(),
        mesh.quadCount(),
        mesh.translucentQuads(),
        tile.array,
        tile.buffer,
        tile.pass,
        translucent,
        null,
        ComparedCells.marksChange(mesh.key()));
  }

  private static void freeBuffers(int array, int buffer) {
    deleteVertexArray(array);
    deleteBuffer(buffer);
  }

  private static int createAtlasTexture() {
    int texture = newTexture();
    glBindTexture(GL_TEXTURE_2D, texture);
    // The linked shader has an active sampler even during warmup and flat-only draws. Start with
    // a complete texture whose opaque black texel preserves the sample before an atlas arrives.
    try (var stack = MemoryStack.stackPush()) {
      var pixel = stack.bytes((byte) 0, (byte) 0, (byte) 0, (byte) 255);
      glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, 1, 1, 0, GL_RGBA, GL_UNSIGNED_BYTE, pixel);
    }
    // Nearest, since a block texture is meant to be seen as square pixels.
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    return texture;
  }

  /// Updates only the rows after the previous settled boundary when the atlas lineage and size
  /// match. Settled rows cannot change within a lineage. A different lineage or size requires new
  /// texture storage.
  private void uploadAtlas(TextureAtlas atlas) {
    glBindTexture(GL_TEXTURE_2D, atlasTexture);
    glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
    boolean grown =
        atlas.lineage().equals(atlasLineage)
            && atlas.width() == atlasWidth
            && atlas.height() == atlasHeight;
    int from = grown ? atlasSettled : 0;
    if (!grown) {
      // Storage first, then the rows that hold textures: the rest is never sampled.
      glTexImage2D(
          GL_TEXTURE_2D,
          0,
          GL_RGBA8,
          atlas.width(),
          atlas.height(),
          0,
          GL_RGBA,
          GL_UNSIGNED_BYTE,
          0L);
    }
    if (atlas.filled() > from) {
      var rows = atlas.rgba().duplicate();
      rows.limit(atlas.filled() * atlas.width() * 4).position(from * atlas.width() * 4);
      glTexSubImage2D(
          GL_TEXTURE_2D,
          0,
          0,
          from,
          atlas.width(),
          atlas.filled() - from,
          GL_RGBA,
          GL_UNSIGNED_BYTE,
          rows);
    }
    atlasLineage = atlas.lineage();
    atlasWidth = atlas.width();
    atlasHeight = atlas.height();
    atlasSettled = grown ? Math.max(atlasSettled, atlas.settled()) : atlas.settled();
    atlasFingerprint = atlas.fingerprint();
  }

  /// Describes a vertex to the vertex array that is bound, reading from the array buffer that is.
  private static void bindAttributes() {
    int stride = TileMesh.VERTEX_BYTES;
    glVertexAttribPointer(0, 3, GL_SHORT, false, stride, 0);
    glVertexAttribPointer(1, 2, GL_UNSIGNED_SHORT, true, stride, 6);
    glVertexAttribIPointer(2, 1, GL_UNSIGNED_SHORT, stride, 10);
    glVertexAttribPointer(3, 4, GL_UNSIGNED_BYTE, true, stride, 12);
    for (int attribute = 0; attribute < 4; attribute++) glEnableVertexAttribArray(attribute);
  }

  /// The center of each translucent quad of the mesh, in blocks from the tile origin on x and z.
  private static float[] centers(TileMesh mesh) {
    int first = mesh.quadCount() - mesh.translucentQuads();
    var data = mesh.vertices().duplicate().order(ByteOrder.LITTLE_ENDIAN);
    int start = data.position();
    var centers = new float[3 * mesh.translucentQuads()];
    for (int quad = 0; quad < mesh.translucentQuads(); quad++) {
      int at = start + (first + quad) * 4 * TileMesh.VERTEX_BYTES;
      float x = 0;
      float y = 0;
      float z = 0;
      for (int corner = 0; corner < 4; corner++) {
        int vertex = at + corner * TileMesh.VERTEX_BYTES;
        x += data.getShort(vertex);
        y += data.getShort(vertex + 2);
        z += data.getShort(vertex + 4);
      }
      centers[3 * quad] = x / (4f * VertexLayout.UNITS);
      centers[3 * quad + 1] = y / (4f * VertexLayout.UNITS);
      centers[3 * quad + 2] = z / (4f * VertexLayout.UNITS);
    }
    return centers;
  }

  // One index buffer serves every tile: quad n is vertices 4n to 4n+3, as triangles (0,1,2) and
  // (0,2,3). It grows to the biggest tile seen. Growing keeps the buffer's name, which is what each
  // tile's vertex array remembers, so no array needs rebinding.
  private void ensureIndices(int quads) {
    if (quads <= indexedQuads) return;
    IntBuffer indices = allocInts(quads * 6);
    try {
      for (int quad = 0; quad < quads; quad++) {
        int vertex = quad * 4;
        indices
            .put(vertex)
            .put(vertex + 1)
            .put(vertex + 2)
            .put(vertex)
            .put(vertex + 2)
            .put(vertex + 3);
      }
      indices.flip();
      if (indexBuffer == 0) indexBuffer = newBuffer();
      glBindBuffer(GL_COPY_WRITE_BUFFER, indexBuffer);
      glBufferData(GL_COPY_WRITE_BUFFER, indices, GL_STATIC_DRAW);
    } finally {
      NativeResources.free(indices);
    }
    indexedQuads = quads;
  }

  private void free(GpuTile tile) {
    var slot = tile.arena();
    if (slot != null) {
      skins.remove(slot);
      return;
    }
    deleteVertexArray(tile.array());
    deleteBuffer(tile.buffer());
    if (tile.translucent() != null) {
      deleteVertexArray(tile.translucent().array);
      deleteBuffer(tile.translucent().indices);
    }
  }

  /// Reads the answers of the set of queries the last frame but one used, if the GPU has them, and
  /// turns to the other set.
  private void readTimers() {
    timerSet = 1 - timerSet;
    if (!timed[timerSet]) return;
    if (glGetQueryObjecti(timers[2 * timerSet + 1], GL_QUERY_RESULT_AVAILABLE) == 0) return;
    stats.gpuOpaqueNanos = glGetQueryObjectui64(timers[2 * timerSet], GL_QUERY_RESULT);
    stats.gpuTranslucentNanos = glGetQueryObjectui64(timers[2 * timerSet + 1], GL_QUERY_RESULT);
    timed[timerSet] = false;
  }

  /// Draws a tile of every kind once, into the framebuffer that is bound, and lets them go. The
  /// driver makes what it needs for each shader state and each kind of buffer the first time it is
  /// drawn, which took 10 to 60 milliseconds, and a view should pay that while it opens and not
  /// when its first tiles come in.
  void warmUp() {
    var vertices =
        ByteBuffer.allocateDirect(2 * 4 * TileMesh.VERTEX_BYTES).order(ByteOrder.LITTLE_ENDIAN);
    var bounds = new Bounds(0, 0, 0, 8);
    var skin = new TileMesh("warm-skin", TilePlan.SKIN, vertices, 2, 1, bounds);
    var whole = new TileMesh("warm", 0, vertices, 2, 1, bounds);
    var marks = new TileMesh("warm-marks", 0, vertices, 2, 1, bounds);
    var camera = Camera.initial();
    var white = new float[3 * MARKS];
    for (int i = 0; i < 8; i++)
      if (!sync(
          null,
          List.of(whole, skin),
          List.of(whole),
          List.of(marks),
          List.of(marks),
          List.of(marks),
          List.of(marks),
          true)) break;
    draw(
        camera.viewProjection(1.6, false),
        camera.eye(),
        null,
        white,
        SeeThrough.OFF,
        2f / 800,
        2f / 500);
    draw(
        camera.viewProjection(1.6, false),
        camera.eye(),
        null,
        white,
        new SeeThrough(14, 3, 6, 10),
        2f / 800,
        2f / 500);
    for (int i = 0; i < 40; i++)
      if (!sync(null, List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), true))
        break;
    skins.forgetOrigin();
    stats.reset();
  }

  /// Whether the scene has anything to draw. A highlight, the plan's cells and the finding markers
  /// are marks on a scene, not a scene.
  boolean isEmpty() {
    return tiles.values().stream()
        .allMatch(tile ->
            tile.pass() == Pass.HIGHLIGHT
                || tile.pass() == Pass.PLAN
                || tile.pass() == Pass.BEFORE_MARKS
                || tile.pass() == Pass.AFTER_MARKS
                || tile.pass() == Pass.FINDING
                || tile.pass() == Pass.ANNOTATION);
  }

  /// Where the world is drawn translucent so what lies beyond it shows: in a sphere, or in front of
  /// an element's cells as the eye sees them.
  ///
  /// @param x the sphere's center in blocks
  /// @param y the center's height in blocks
  /// @param z the center's depth in blocks
  /// @param radius its radius in blocks, or zero for no sphere
  /// @param element the element's cells as boxes, or empty for none. The same list should be given
  ///   for every frame while the cells stay the same, since a new one is uploaded again
  record SeeThrough(float x, float y, float z, float radius, List<LanguageServer.Box> element) {
    static final SeeThrough OFF = new SeeThrough(0, 0, 0, 0);

    SeeThrough(float x, float y, float z, float radius) {
      this(x, y, z, radius, List.of());
    }

    /// The see-through of a frame `camera` draws, whose sphere is around the camera's target.
    static SeeThrough of(Camera camera, float radius, List<LanguageServer.Box> element) {
      return new SeeThrough(
          (float) camera.x(), (float) camera.y(), (float) camera.z(), radius, element);
    }

    /// Where along `ray` a face of the world is dimmed, by its distance in lengths of the ray's
    /// direction. A dimmed face is blended without writing depth, so what lies behind it is drawn,
    /// and picking has to look past it too. This is the fragment shader's `uSeePass` test put as a
    /// question about a ray. Keep the two in step.
    DoublePredicate dimmed(Ray ray) {
      var from = ray.origin();
      var toward = ray.direction();
      if (!element.isEmpty()) {
        double far = farSide(ray);
        return distance -> distance < far;
      }
      return distance -> {
        double dx = from[0] + distance * toward[0] - x;
        double dy = from[1] + distance * toward[1] - y;
        double dz = from[2] + distance * toward[2] - z;
        return dx * dx + dy * dy + dz * dz < (double) radius * radius;
      };
    }

    // What SeeThroughDepth draws at a pixel, for the pixel's ray: the farthest the ray leaves any
    // of the element's grown boxes, or zero when it crosses none.
    private double farSide(Ray ray) {
      double margin = SeeThroughDepth.MARGIN;
      double far = 0;
      for (var box : element) {
        var crossing =
            ray.crossing(
                new double[] {box.minX() - margin, box.minY() - margin, box.minZ() - margin},
                new double[] {
                  box.maxX() + 1 + margin, box.maxY() + 1 + margin, box.maxZ() + 1 + margin
                });
        if (crossing != null) far = Math.max(far, crossing[1]);
      }
      return far;
    }
  }

  /// Says how the next frames, of `width` by `height` pixels, show a comparison.
  void compareAs(ComparisonLook look, int width, int height) {
    split = look.split();
    highlighted = look.highlighted();
    this.width = width;
    this.height = height;
  }

  /// Where After begins, in pixels from the left edge.
  private int divider() {
    return (int) Math.round(split * width);
  }

  /// Draws each side of the comparison within its own part of the frame.
  private void drawSides(Runnable before, Runnable after) {
    if (!comparing) return;
    int at = divider();
    glEnable(GL_SCISSOR_TEST);
    if (at > 0) {
      glScissor(0, 0, at, height);
      before.run();
    }
    if (at < width) {
      glScissor(at, 0, width - at, height);
      after.run();
    }
    glDisable(GL_SCISSOR_TEST);
  }

  /// Draws the visible scene into the bound framebuffer.
  ///
  /// @param matrix the camera's column-major view and projection
  /// @param cutRegion the cells left out, or null for none
  /// @param markRgb [#MARKS] RGB triplets, with each channel from 0 to 1
  /// @param see where the world is drawn translucent
  /// @param eye the camera's position in blocks, which orders the translucent quads
  /// @param pixelX horizontal normalized device coordinate units per logical pixel
  /// @param pixelY vertical normalized device coordinate units per logical pixel
  void draw(
      float[] matrix,
      double[] eye,
      @Nullable CutRegion cutRegion,
      float[] markRgb,
      SeeThrough see,
      float pixelX,
      float pixelY) {
    draw(matrix, eye, cutRegion, markRgb, see, pixelX, pixelY, Stage.NONE);
  }

  /// Draws the visible scene as [#draw(float[], double[], CutRegion, float[], SeeThrough, float,
  /// float)] does, with the fog and the ground grid `stage` asks for.
  void draw(
      float[] matrix,
      double[] eye,
      @Nullable CutRegion cutRegion,
      float[] markRgb,
      SeeThrough see,
      float pixelX,
      float pixelY,
      Stage stage) {
    frustum = new Frustum(matrix);
    // The nearest tiles first, so the depth test turns away what the far ones draw behind them.
    var byDistance = new ArrayList<>(tiles.values());
    byDistance.sort(Comparator.comparingDouble(tile -> distance(tile, eye)));
    nearToFar = byDistance;
    sortsLeft = SORTS_PER_FRAME;
    waterWaiting = false;
    sortUntil = System.nanoTime() + SORT_NANOS_PER_FRAME;
    eyeNow = eye;
    readTimers();
    drawBackdrop(markRgb, stage, pixelX, pixelY);
    glEnable(GL_DEPTH_TEST);
    glDisable(GL_CULL_FACE);
    glBeginQuery(TIME_ELAPSED, timers[2 * timerSet]);
    int far = drawFarDepth(matrix, see);
    glUseProgram(program);
    glUniformMatrix4fv(viewProjection, false, matrix);
    glUniform1i(atlasSampler, 0);
    cutLow = cutRegion == null ? CutRegion.noLowCorner() : cutRegion.lowCorner();
    cutHigh = cutRegion == null ? CutRegion.noHighCorner() : cutRegion.highCorner();
    glUniform3f(cutLowUniform, cutLow[0], cutLow[1], cutLow[2]);
    glUniform3f(cutHighUniform, cutHigh[0], cutHigh[1], cutHigh[2]);
    glUniform3fv(markColors, markRgb);
    glUniform1f(ghost, 1f);
    glUniform1i(annotation, 0);
    glUniform2f(annotationPixels, pixelX, pixelY);
    useFog(eye, stage);
    useFarDepth(far, matrix, pixelX);
    glActiveTexture(GL_TEXTURE0);
    glBindTexture(GL_TEXTURE_2D, atlasTexture);
    hidden.bind();
    drawWorld(see);

    glEnable(GL_POLYGON_OFFSET_FILL);
    glPolygonOffset(-1f, -1f);
    drawPass(Pass.DESIGN);
    drawSides(() -> drawPass(Pass.BEFORE), () -> drawPass(Pass.AFTER));
    glDisable(GL_POLYGON_OFFSET_FILL);
    glEndQuery(TIME_ELAPSED);
    drawGrid(matrix, markRgb, stage, eye);

    glBeginQuery(TIME_ELAPSED, timers[2 * timerSet + 1]);
    drawTranslucent(eye, see);
    glEndQuery(TIME_ELAPSED);
    timed[timerSet] = true;

    glEnable(GL_POLYGON_OFFSET_FILL);
    glPolygonOffset(-2f, -2f);
    glEnable(GL_BLEND);
    glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
    glDepthMask(false);
    glDepthFunc(GL_LEQUAL);
    drawSides(() -> drawPass(Pass.BEFORE_MARKS), () -> drawPass(Pass.AFTER_MARKS));
    drawPass(Pass.PLAN);
    drawPass(Pass.HIGHLIGHT);

    glPolygonOffset(-3f, -3f);
    glDepthFunc(GL_GREATER);
    glUniform1f(ghost, HIDDEN_OPACITY);
    drawPass(Pass.FINDING);
    glDepthFunc(GL_LEQUAL);
    glUniform1f(ghost, 1f);
    drawPass(Pass.FINDING);
    if (annotationsThroughTerrain) glDisable(GL_DEPTH_TEST);
    glUniform1i(annotation, 1);
    drawPass(Pass.ANNOTATION);
    glUniform1i(annotation, 0);
    glEnable(GL_DEPTH_TEST);
    glDepthFunc(GL_LESS);
    glDepthMask(true);
    glDisable(GL_BLEND);
    glDisable(GL_POLYGON_OFFSET_FILL);
  }

  // Only behind a scene: an empty one stays the flat canvas, which is what tells a frame with
  // nothing drawn from a drawn one. pixelY over pixelX is the width over the height.
  private void drawBackdrop(float[] markRgb, Stage stage, float pixelX, float pixelY) {
    if (stage.canvasRgb() == null || isEmpty()) return;
    int first = 3 * MarkStyle.GLOW;
    backdrop.draw(
        stage.canvasRgb(), Arrays.copyOfRange(markRgb, first, first + 3), pixelY / pixelX);
  }

  private void useFog(double[] eye, Stage stage) {
    float[] canvas = stage.canvasRgb();
    glUniform3f(eyeUniform, (float) eye[0], (float) eye[1], (float) eye[2]);
    if (canvas == null) {
      glUniform3f(fogUniform, 0, 0, 0);
      return;
    }
    // The fog starts a little past the target, so what the camera looks at keeps its color and
    // only what lies beyond it recedes.
    double start = Math.max(FOG_MIN_START, 1.1 * stage.distance());
    double depth = Math.max(FOG_MIN_DEPTH, 2.5 * stage.distance());
    glUniform3f(fogColorUniform, canvas[0], canvas[1], canvas[2]);
    glUniform3f(fogUniform, (float) start, (float) (start + depth), FOG_THICKEST);
  }

  // The grid goes after the opaque scene, which hides it, and before the water, which tints it.
  // It switches programs, so this one is made current again for the passes after it.
  private void drawGrid(float[] matrix, float[] markRgb, Stage stage, double[] eye) {
    if (stage.gridWeight() <= 0) return;
    var world = new ArrayList<Bounds>();
    var design = new ArrayList<Bounds>();
    for (GpuTile tile : tiles.values()) {
      if (tile.pass() == Pass.WORLD) world.add(tile.bounds());
      else if (tile.pass().isBlocks()) design.add(tile.bounds());
    }
    var floor = GroundGrid.floor(world, design);
    if (floor.isEmpty()) return;
    if (floor.get().behind()) coverWater(eye);
    int first = 3 * MarkStyle.GRID;
    grid.draw(
        matrix,
        stage.target(),
        stage.distance(),
        floor.get(),
        Arrays.copyOfRange(markRgb, first, first + 6),
        stage.gridWeight());
    glUseProgram(program);
  }

  // A grid behind the scene shows only where the depth is still clear, but water writes no depth,
  // and a far tile's water has no ground drawn under it. So the water marks its pixels first, at
  // WATER_MARK and only where nothing is drawn yet. The water drawn after the grid is nearer than
  // the mark, so it is drawn as it would be without it.
  private void coverWater(double[] eye) {
    long counted = stats.translucentQuads;
    glColorMask(false, false, false, false);
    glDepthRange(WATER_MARK, WATER_MARK);
    glDepthFunc(GL_LESS);
    drawTranslucentPass(Pass.WORLD, eye);
    drawTranslucentBlocks(eye);
    glDepthRange(0, 1);
    glColorMask(true, true, true, true);
    stats.translucentQuads = counted;
  }

  /// Whether an element has been drawn see-through, which is what first makes the pass for its far
  /// side. A scene that never does holds nothing for it.
  boolean hasFarDepth() {
    return farDepth != null;
  }

  // The texture of the element's far side, or 0 when no element is seen through to.
  private int drawFarDepth(float[] matrix, SeeThrough see) {
    if (see.element().isEmpty()) return 0;
    if (farDepth == null) farDepth = new SeeThroughDepth();
    return farDepth.draw(matrix, see.element());
  }

  // Without an element the sampler stays on the atlas's unit, so it never names an empty one.
  private void useFarDepth(int far, float[] matrix, float pixelX) {
    glUniform1i(seeElement, far == 0 ? 0 : 1);
    glUniform1i(farSampler, far == 0 ? 0 : FAR_UNIT);
    if (far == 0) return;
    var viewport = new int[4];
    glGetIntegerv(GL_VIEWPORT, viewport);
    // pixelX is a logical pixel in clip units, of which the viewport is two across.
    glUniform1f(softUniform, EDGE_PIXELS * pixelX * viewport[2] / 2);
    // The matrix's second row is the camera's up vector scaled by the focal length.
    double focal = Math.sqrt(matrix[1] * matrix[1] + matrix[5] * matrix[5] + matrix[9] * matrix[9]);
    glUniform1f(marginUniform, (float) (SeeThroughDepth.MARGIN * focal * viewport[3] / 2));
    glActiveTexture(GL_TEXTURE0 + FAR_UNIT);
    glBindTexture(GL_TEXTURE_2D, far);
  }

  private static boolean seesThrough(SeeThrough see) {
    return see.radius() > 0 || !see.element().isEmpty();
  }

  // Draw the terrain see-through leaves opaque first so it can still occlude the dimmed terrain.
  // Blend the dimmed faces in opaque-pass order with depth writes off, so later design cells can
  // show through them. The separate water pass handles the scene's translucent geometry.
  private void drawWorld(SeeThrough see) {
    if (!seesThrough(see)) {
      glUniform1i(seePass, 0);
      drawPass(Pass.WORLD);
      return;
    }
    glUniform4f(seeSphere, see.x(), see.y(), see.z(), see.radius());
    glUniform1i(seePass, 1);
    drawPass(Pass.WORLD);
    glEnable(GL_BLEND);
    glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
    glDepthMask(false);
    glUniform1i(seePass, 2);
    drawPass(Pass.WORLD);
    glDepthMask(true);
    glDisable(GL_BLEND);
    glUniform1i(seePass, 0);
  }

  /// Whether a tile of the world or the design is wholly outside the view. The marks are few and
  /// small, and always drawn.
  private boolean culled(GpuTile tile, Pass pass) {
    return pass.budgeted() && frustum != null && !frustum.sees(tile.bounds());
  }

  // Whether a tile lies wholly inside the region left out, so nothing of it is left to show. The
  // edges compare strictly, so a face on the region's edge never decides it.
  private boolean inCut(Bounds bounds) {
    return bounds.minX() > cutLow[0]
        && bounds.maxX() < cutHigh[0]
        && bounds.minY() > cutLow[1]
        && bounds.maxY() + 1L < cutHigh[1]
        && bounds.minZ() > cutLow[2]
        && bounds.maxZ() < cutHigh[2];
  }

  /// Hides the compared cells while the world is drawn, and only then: the blocks that take their
  /// place lie in the same cells.
  private void hideFor(Pass pass) {
    if (pass == Pass.WORLD) hidden.from(worldIsBefore ? divider() : 0);
    else hidden.off();
    glUniform1i(fadeUniform, pass == Pass.WORLD && comparing && highlighted ? 1 : 0);
  }

  // The opaque quads of the pass's tiles, which are the first of each mesh.
  private void drawPass(Pass pass) {
    hideFor(pass);
    for (GpuTile tile : nearToFar) {
      if (tile.pass() != pass || tile.inArena()) continue;
      if (!highlighted && tile.marksChange()) continue;
      Bounds bounds = tile.bounds();
      if (inCut(bounds)) continue;
      if (culled(tile, pass)) continue;
      int quads = tile.quadCount() - tile.translucentQuads();
      if (quads == 0) continue;
      glUniform3f(origin, bounds.ox(), pass == Pass.ANNOTATION ? bounds.minY() : 0, bounds.oz());
      glBindVertexArray(tile.array());
      glDrawElements(GL_TRIANGLES, quads * 6, GL_UNSIGNED_INT, 0L);
      stats.tilesDrawn++;
      stats.opaqueQuads += quads;
    }
    // The skins are the farthest tiles, and go last.
    if (pass == Pass.WORLD) {
      // The draw that comes here set it first.
      stats.opaqueQuads += skins.draw(false, Objects.requireNonNull(frustum), eyeNow);
      stats.skinBufferBytes = skins.bytes();
    }
  }

  // The translucent quads of the world, then of the design, each from far to near. They are blended
  // and do not write depth, so the opaque scene already drawn hides them where it is in front, and
  // they hide nothing. The design's are pulled toward the camera as its opaque quads are. The depth
  // mask, the blend and the offset are put back as they were found, since the passes after this one
  // set their own and a draw after those must not inherit these.
  private void drawTranslucent(double[] eye, SeeThrough see) {
    // Pass 3 fades what see-through dims and draws the rest whole.
    glUniform1i(seePass, seesThrough(see) ? 3 : 0);
    glEnable(GL_BLEND);
    glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
    glDepthMask(false);
    drawTranslucentPass(Pass.WORLD, eye);
    // The element's own water lies short of its far side and is what is being looked at. Only the
    // world stands in front of an element.
    if (!see.element().isEmpty()) glUniform1i(seePass, 0);
    glEnable(GL_POLYGON_OFFSET_FILL);
    glPolygonOffset(-1f, -1f);
    drawTranslucentBlocks(eye);
    glDisable(GL_POLYGON_OFFSET_FILL);
    glDepthMask(true);
    glDisable(GL_BLEND);
    glUniform1i(seePass, 0);
  }

  private void drawTranslucentBlocks(double[] eye) {
    drawTranslucentPass(Pass.DESIGN, eye);
    drawSides(
        () -> drawTranslucentPass(Pass.BEFORE, eye), () -> drawTranslucentPass(Pass.AFTER, eye));
  }

  private void drawTranslucentPass(Pass pass, double[] eye) {
    hideFor(pass);
    // The skins are far, so their water is drawn first, the farthest block of it first.
    if (pass == Pass.WORLD)
      stats.translucentQuads += skins.draw(true, Objects.requireNonNull(frustum), eye);
    var farToNear = new ArrayList<GpuTile>();
    for (GpuTile tile : tiles.values()) {
      if (tile.pass() == pass
          && !tile.inArena()
          && tile.translucent() != null
          && !inCut(tile.bounds())
          && !culled(tile, pass)) farToNear.add(tile);
    }
    farToNear.sort(Comparator.comparingDouble((GpuTile tile) -> distance(tile, eye)).reversed());
    // The nearest tiles are sorted first, since a wrong order is plainest close up.
    var nearest = new ArrayList<>(farToNear);
    java.util.Collections.reverse(nearest);
    var drawn = new java.util.HashSet<GpuTile>();
    for (GpuTile tile : nearest) if (sort(tile, eye)) drawn.add(tile);
    for (GpuTile tile : farToNear) {
      if (!drawn.contains(tile)) continue;
      Bounds bounds = tile.bounds();
      glUniform3f(origin, bounds.ox(), 0, bounds.oz());
      // The list above holds only tiles with water.
      var water = Objects.requireNonNull(tile.translucent());
      glBindVertexArray(water.array);
      glDrawElements(GL_TRIANGLES, water.count * 6, GL_UNSIGNED_INT, 0L);
      stats.translucentQuads += water.count;
    }
  }

  /// Whether the last draw skipped a tile's water, which the next draw has to add. Each draw sorts
  /// at least one waiting tile, so asking again always ends.
  boolean waterWaiting() {
    return waterWaiting;
  }

  /// The squared distance in the ground plane from the eye to the middle of the tile's columns.
  private static double distance(GpuTile tile, double[] eye) {
    Bounds bounds = tile.bounds();
    double dx = bounds.ox() + 0.5 * TilePlan.TILE_BLOCKS - eye[0];
    double dz = bounds.oz() + 0.5 * TilePlan.TILE_BLOCKS - eye[2];
    return dx * dx + dz * dz;
  }

  /// Fills a standalone tile's translucent indices from far to near. After the initial sort, update
  /// only nearby tiles when the camera moves far enough. A tile above [#SORT_LIMIT] gets indices in
  /// file order once.
  ///
  /// @return whether the tile has indices to draw: false for a tile never sorted, which waits for a
  ///   frame that has room
  private boolean sort(GpuTile tile, double[] eye) {
    Translucent t = Objects.requireNonNull(tile.translucent());
    Bounds bounds = tile.bounds();
    boolean first = Double.isNaN(t.sortedX);
    boolean moved =
        Math.abs(eye[0] - t.sortedX) >= SORT_STEP
            || Math.abs(eye[1] - t.sortedY) >= SORT_STEP
            || Math.abs(eye[2] - t.sortedZ) >= SORT_STEP;
    // Water that is far from the eye keeps the order it had: it is a few pixels, and sorting it
    // each time the camera moves is what a view of a sea of tiles cannot afford.
    boolean far = distance(tile, eye) > SORT_RANGE * SORT_RANGE;
    if (!first && (!moved || far || t.count > SORT_LIMIT)) return true;
    if (sortsLeft <= 0 || (sortsLeft < SORTS_PER_FRAME && System.nanoTime() >= sortUntil)) {
      waterWaiting |= first;
      return !first;
    }
    sortsLeft--;
    long sortBegun = System.nanoTime();
    int[] order = new int[t.count];
    if (t.count <= SORT_LIMIT) {
      // Nonnegative floats sort by their bit patterns. Pack squared distance in the high bits
      // and the quad index in the low bits so one sort also resolves equal distances.
      long[] keys = new long[t.count];
      for (int quad = 0; quad < t.count; quad++) {
        double dx = bounds.ox() + t.centers[3 * quad] - eye[0];
        double dy = t.centers[3 * quad + 1] - eye[1];
        double dz = bounds.oz() + t.centers[3 * quad + 2] - eye[2];
        float distance = (float) (dx * dx + dy * dy + dz * dz);
        keys[quad] = ((long) Float.floatToIntBits(distance) << 32) | quad;
      }
      Arrays.sort(keys);
      // Farthest first.
      for (int rank = 0; rank < t.count; rank++)
        order[rank] = (int) (keys[t.count - 1 - rank] & 0xffffffffL);
    } else {
      for (int quad = 0; quad < t.count; quad++) order[quad] = quad;
    }
    int firstQuad = tile.quadCount() - tile.translucentQuads();
    IntBuffer indices = allocInts(t.count * 6);
    try {
      for (int rank = 0; rank < t.count; rank++) {
        int vertex = (firstQuad + order[rank]) * 4;
        indices
            .put(vertex)
            .put(vertex + 1)
            .put(vertex + 2)
            .put(vertex)
            .put(vertex + 2)
            .put(vertex + 3);
      }
      indices.flip();
      // The index buffer is a vertex array's state, which this binds the array to set.
      glBindVertexArray(t.array);
      glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, t.indices);
      glBufferData(GL_ELEMENT_ARRAY_BUFFER, indices, GL_DYNAMIC_DRAW);
    } finally {
      NativeResources.free(indices);
    }
    t.sortedX = eye[0];
    t.sortedY = eye[1];
    t.sortedZ = eye[2];
    stats.sortNanos += System.nanoTime() - sortBegun;
    stats.sorts++;
    return true;
  }

  /// Lets go of the mesh of every tile that has been sent, as the collector may once the source has
  /// dropped them, at a moment a test chooses.
  void releaseMeshesForTest() {
    for (GpuTile tile : tiles.values()) tile.mesh().clear();
  }

  /// Deletes every GL object this scene made.
  void release() {
    for (int timer : timers) deleteQuery(timer);
    skins.release();
    for (GpuTile tile : tiles.values()) free(tile);
    tiles.clear();
    for (GpuTile tile : toFree) free(tile);
    toFree.clear();
    if (partial != null) freeBuffers(partial.array, partial.buffer);
    partial = null;
    deleteTexture(atlasTexture);
    if (indexBuffer != 0) deleteBuffer(indexBuffer);
    deleteProgram(program);
    hidden.release();
    grid.release();
    backdrop.release();
    if (farDepth != null) farDepth.release();
    farDepth = null;
    indexBuffer = 0;
    atlasFingerprint = null;
    indexedQuads = 0;
  }
}
