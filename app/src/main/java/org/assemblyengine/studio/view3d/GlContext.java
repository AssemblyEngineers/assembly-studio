package org.assemblyengine.studio.view3d;

import static org.assemblyengine.studio.view3d.NativeResources.freed;
import static org.assemblyengine.studio.view3d.NativeResources.made;
import static org.assemblyengine.studio.view3d.NativeResources.making;
import static org.lwjgl.opengl.GL11C.GL_RENDERER;
import static org.lwjgl.opengl.GL11C.GL_VERSION;
import static org.lwjgl.opengl.GL11C.glFinish;
import static org.lwjgl.opengl.GL11C.glGetString;

import java.nio.IntBuffer;
import org.assemblyengine.studio.view3d.NativeResources.Kind;
import org.lwjgl.PointerBuffer;
import org.lwjgl.opengl.CGL;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.MemoryStack;

/// An OpenGL 4.1 core context with no window and no drawable, made current on the calling thread.
///
/// This is the only place that touches CGL, and it must be created, used and closed on one thread:
/// a context belongs to the thread it is current on. There is no GLFW and no first-thread
/// requirement, so Swing keeps the application's main thread. Rendering goes into a framebuffer
/// object that [FrameBuffer] owns.
///
/// The LWJGL classes load their natives on first use, which is the first time a 3D view opens.
final class GlContext implements AutoCloseable {
  // kCGLOGLPVersion_GL4_Core. LWJGL's CGL class has no constant for it.
  private static final int PROFILE_GL4_CORE = 0x4100;
  private static final boolean SOFTWARE_ALLOWED =
      "1".equals(System.getenv("STUDIO_SOFTWARE_OPENGL"));

  private final long context;
  private final String description;

  private GlContext(long context, String description) {
    this.context = context;
    this.description = description;
  }

  /// Creates the context and makes it current on this thread.
  ///
  /// @throws IllegalStateException when the platform has no accelerated 4.1 core profile, which
  ///   includes every platform but macOS and, unless STUDIO_SOFTWARE_OPENGL is 1, a virtual machine
  static GlContext create() {
    long handle;
    try (MemoryStack stack = MemoryStack.stackPush()) {
      IntBuffer attributes =
          stack.ints(
              // A virtual machine has no graphics hardware to offer, and the hidden test machine
              // says so. Anywhere else the slow software renderer would hide a real problem.
              SOFTWARE_ALLOWED ? CGL.kCGLPFAClosestPolicy : CGL.kCGLPFAAccelerated,
              // Without this, a JVM that has started AWT gets error 10017 (no connection) for
              // the format, even though it works before AWT starts.
              CGL.kCGLPFAAllowOfflineRenderers,
              CGL.kCGLPFAOpenGLProfile,
              PROFILE_GL4_CORE,
              CGL.kCGLPFAColorSize,
              24,
              CGL.kCGLPFADepthSize,
              24,
              0);
      PointerBuffer format = stack.mallocPointer(1);
      IntBuffer formats = stack.mallocInt(1);
      making(Kind.PIXEL_FORMAT);
      check(CGL.CGLChoosePixelFormat(attributes, format, formats), "CGLChoosePixelFormat");
      made(Kind.PIXEL_FORMAT, format.get(0));
      handle = createContext(stack, format.get(0));
    }
    try {
      check(CGL.CGLSetCurrentContext(handle), "CGLSetCurrentContext");
      // CGL's static initializer has already loaded the OpenGL framework, so GL.create() is not
      // needed, and it fails here.
      GL.createCapabilities();
      return new GlContext(
          handle, glGetString(GL_RENDERER) + ", OpenGL " + glGetString(GL_VERSION));
    } catch (RuntimeException | Error e) {
      CGL.CGLSetCurrentContext(0);
      destroy(handle);
      throw e;
    }
  }

  // The context keeps what it needs of the pixel format, so the format goes whether or not the
  // context could be made.
  private static long createContext(MemoryStack stack, long format) {
    try {
      PointerBuffer created = stack.mallocPointer(1);
      making(Kind.CONTEXT);
      check(CGL.CGLCreateContext(format, 0, created), "CGLCreateContext");
      made(Kind.CONTEXT, created.get(0));
      return created.get(0);
    } finally {
      CGL.CGLDestroyPixelFormat(format);
      freed(Kind.PIXEL_FORMAT, format);
    }
  }

  private static void destroy(long context) {
    CGL.CGLDestroyContext(context);
    freed(Kind.CONTEXT, context);
  }

  /// The graphics device and driver version the context runs on.
  String description() {
    return description;
  }

  private static void check(int error, String operation) {
    if (error != 0) throw new IllegalStateException(operation + " returned error " + error + ".");
  }

  /// Releases the current-context binding and destroys the context. GL objects made in it must be
  /// deleted first.
  @Override
  public void close() {
    // A closing preview may still have asynchronous pixel reads in flight. Tearing down its
    // context then can crash a second preview inside the macOS pixel converter. Drain once on
    // this render thread, after releasing the framebuffers and before dropping the binding.
    glFinish();
    CGL.CGLSetCurrentContext(0);
    destroy(context);
    GL.setCapabilities(null);
  }
}
