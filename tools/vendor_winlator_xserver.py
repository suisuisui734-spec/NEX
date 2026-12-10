#!/usr/bin/env python3
"""Prepare the pinned Winlator-App LGPL X11 server and GLES renderer for NEX."""
from __future__ import annotations
import argparse
import re
from pathlib import Path
import shutil
import subprocess

PINNED_COMMIT = "f8a211ce7fd776de9a2642b45d166016876eaa86"
PACKAGES = ("xserver", "xconnector", "renderer", "math")
CORE_FILES = ("Bitmask.java", "Callback.java", "ImageUtils.java", "CursorLocker.java",
              "ArrayUtils.java", "StringUtils.java")
NATIVE_SOURCES = (
    "drawable.c", "gpu_image.c", "gpu_helper.c", "sysvshared_memory.c",
    "xconnector_epoll.c", "xinput_stream.c", "xoutput_stream.c",
    "arrays.c", "ring_buffer.c", "wine_registry_editor.c",
)
GLADIO_SOURCES = (
    "main.c", "gl_context.c", "gl_renderer.c", "request_handler.c",
    "shader_material.c", "shader_converter.c", "gl_formats.c",
    "gl_texture.c", "attrib_stack.c", "gl_query.c",
    "compressed_texture.c", "arb_program.c", "gl_buffer.c",
    "gl_vao.c", "gl_framebuffer.c",
)

def fail(message: str) -> None:
    raise SystemExit("ERROR: " + message)

def write(path: Path, content: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(content, encoding="utf-8", newline="\n")

def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("upstream", type=Path)
    parser.add_argument("--repo", type=Path, default=Path(__file__).resolve().parents[1])
    args = parser.parse_args()
    upstream, repo = args.upstream.resolve(), args.repo.resolve()
    src = upstream / "app/src/main/java/com/winlator"
    cpp = upstream / "app/src/main/cpp/winlator"
    if not src.is_dir() or not cpp.is_dir():
        fail("Winlator-App checkout is incomplete.")
    if (upstream / ".git").exists():
        commit = subprocess.check_output(
            ["git", "-C", str(upstream), "rev-parse", "HEAD"], text=True
        ).strip()
        if commit != PINNED_COMMIT:
            fail(f"upstream pin mismatch: expected {PINNED_COMMIT}, got {commit}")

    dst = repo / "android-app/src/main/java/com/winlator"
    if dst.exists():
        shutil.rmtree(dst)
    dst.mkdir(parents=True)
    for package in PACKAGES:
        shutil.copytree(src / package, dst / package)
    (dst / "core").mkdir(exist_ok=True)
    for name in CORE_FILES:
        shutil.copy2(src / "core" / name, dst / "core" / name)
    (dst / "widget").mkdir(exist_ok=True)
    shutil.copy2(src / "widget/XServerView.java", dst / "widget/XServerView.java")
    (dst / "sysvshm").mkdir(exist_ok=True)
    shutil.copy2(src / "sysvshm/SysVSharedMemory.java", dst / "sysvshm/SysVSharedMemory.java")

    # Adapt XServer from the full Winlator app host to a plain Android Activity.
    server = dst / "xserver/XServer.java"
    text = server.read_text(encoding="utf-8")
    text = text.replace("import com.winlator.XServerDisplayActivity;", "import android.app.Activity;")
    text = text.replace("import com.winlator.contentdialog.DebugDialog;", "import android.util.Log;")
    text = text.replace("import com.winlator.winhandler.WinHandler;", "")
    text = text.replace("public final XServerDisplayActivity activity;", "public final Activity activity;")
    text = text.replace("private WinHandler winHandler;", "private WindowFocusController windowFocusController;")
    text = text.replace("public XServer(XServerDisplayActivity activity, ScreenInfo screenInfo)",
                        "public XServer(Activity activity, ScreenInfo screenInfo)")
    text = text.replace(
        "public class XServer {\n",
        "public class XServer {\n"
        "    public interface WindowFocusController { void bringToFront(String className, long handle); }\n"
    )
    text = text.replace(
        "    public WinHandler getWinHandler() {\n"
        "        return winHandler;\n"
        "    }\n\n"
        "    public void setWinHandler(WinHandler winHandler) {\n"
        "        this.winHandler = winHandler;\n"
        "    }\n",
        "    public void setWindowFocusController(WindowFocusController controller) {\n"
        "        this.windowFocusController = controller;\n"
        "    }\n\n"
        "    public void bringToFront(String className, long handle) {\n"
        "        if (windowFocusController != null) windowFocusController.bringToFront(className, handle);\n"
        "    }\n"
    )
    text = text.replace(
        '        DebugDialog debugDialog = activity.getDebugDialog();\n'
        '        if (debugDialog != null) debugDialog.call("xserver:"+line);',
        '        Log.d("NEX-XSERVER", line);'
    )
    if any(token in text for token in ("XServerDisplayActivity", "DebugDialog", "WinHandler")):
        fail("XServer application-host references remain after adaptation.")
    if "setWindowFocusController" not in text or "bringToFront(String className" not in text:
        fail("XServer focus-controller adapter was not installed.")
    write(server, text)

    desktop_helper = dst / "xserver/DesktopHelper.java"
    text = desktop_helper.read_text(encoding="utf-8")
    text = text.replace("import androidx.collection.ArrayMap;", "import android.util.ArrayMap;")
    text = text.replace("import com.winlator.winhandler.WinHandler;", "")
    text = text.replace("        WinHandler winHandler = xServer.getWinHandler();\n", "")
    text = text.replace("winHandler.bringToFront(", "xServer.bringToFront(")
    if "WinHandler" in text or "winHandler" in text:
        fail("DesktopHelper still requires WinHandler.")
    write(desktop_helper, text)

    # Relative mouse capture currently has no NEX host-input bridge. Retain the
    # normal X11 pointer events and make the unsupported relative branch inert.
    input_manager = dst / "xserver/InputDeviceManager.java"
    text = input_manager.read_text(encoding="utf-8")
    text = text.replace("import com.winlator.winhandler.MouseEventFlags;", "")
    text = text.replace("import com.winlator.winhandler.WinHandler;", "")
    press_branch = """        if (xServer.isRelativeMouseMovement()) {
            WinHandler winHandler = xServer.getWinHandler();
            int wheelDelta = button == Pointer.Button.BUTTON_SCROLL_UP ? MOUSE_WHEEL_DELTA : (button == Pointer.Button.BUTTON_SCROLL_DOWN ? -MOUSE_WHEEL_DELTA : 0);
            winHandler.mouseEvent(MouseEventFlags.getFlagFor(button, true), 0, 0, wheelDelta);
        }"""
    release_branch = """        if (xServer.isRelativeMouseMovement()) {
            WinHandler winHandler = xServer.getWinHandler();
            winHandler.mouseEvent(MouseEventFlags.getFlagFor(button, false), 0, 0, 0);
        }"""
    text = text.replace(press_branch, "        if (xServer.isRelativeMouseMovement()) return;")
    text = text.replace(release_branch, "        if (xServer.isRelativeMouseMovement()) return;")
    if "WinHandler" in text or "MouseEventFlags" in text:
        fail("InputDeviceManager still requires WinHandler.")
    write(input_manager, text)

    # Keyboard protocol handling only needs Android key events. Gamepad translation
    # is integrated through NEX's input layer later, not Winlator's app-level helper.
    keyboard = dst / "xserver/Keyboard.java"
    text = keyboard.read_text(encoding="utf-8")
    text = text.replace("import androidx.collection.ArraySet;", "import android.util.ArraySet;")
    text = text.replace("import com.winlator.core.AppUtils;", "")
    text = text.replace("import com.winlator.inputcontrols.ExternalController;", "")
    text = text.replace(
        "if (ExternalController.isGameController(event.getDevice())) return false;", "")
    text = text.replace(
        "AppUtils.runDelayed(() -> xServer.injectKeyRelease(xKeycode), 30);",
        "xServer.injectKeyRelease(xKeycode);")
    if "AppUtils" in text or "ExternalController" in text:
        fail("Keyboard still requires Winlator app-level input classes.")
    write(keyboard, text)

    # Omit Winlator's FPS-overlay callback; NEX has a separate renderer telemetry layer.
    draw_requests = dst / "xserver/requests/DrawRequests.java"
    text = draw_requests.read_text(encoding="utf-8")
    overlay = """            if (srcDrawableId != client.xServer.activity.frameRatingWindowId) {
                Window srcWindow =  client.xServer.windowManager.getWindow(srcDrawableId);
                client.xServer.activity.changeFrameRatingVisibility(srcWindow, true);
            }
"""
    if overlay not in text:
        fail("Winlator FPS overlay callback block not found.")
    text = text.replace(overlay, "")
    if "frameRatingWindowId" in text or "changeFrameRatingVisibility" in text:
        fail("DrawRequests still depends on Winlator FPS overlay.")
    write(draw_requests, text)

    # Keep this X server implementation independent of Winlator's container/launcher.
    for path in dst.rglob("*.java"):
        text = path.read_text(encoding="utf-8")
        text = text.replace("import androidx.collection.ArrayMap;", "import android.util.ArrayMap;")
        text = text.replace('System.loadLibrary("winlator")', 'System.loadLibrary("nex_xserver")')
        text = text.replace('System.loadLibrary("gladiorenderer")', 'System.loadLibrary("nex_xserver")')
        if path.name == "GLRenderer.java":
            text = text.replace("import com.winlator.R;", "import com.suisuisui.nex.R;")
        write(path, text)

    # Add the X11 SHAPE 1.1 protocol extension and connect its regions to input/rendering.
    shape_source = repo / "tools/patches/ShapeExtension.java"
    if not shape_source.is_file():
        fail("NEX ShapeExtension source is missing.")
    shape_target = dst / "xserver/extensions/ShapeExtension.java"
    shutil.copy2(shape_source, shape_target)

    server = dst / "xserver/XServer.java"
    text = server.read_text(encoding="utf-8")
    import_anchor = "import com.winlator.xserver.extensions.XInputExtension;\n"
    if import_anchor not in text:
        fail("XServer XInputExtension import anchor not found.")
    if "import com.winlator.xserver.extensions.ShapeExtension;" not in text:
        text = text.replace(import_anchor, import_anchor +
                            "import com.winlator.xserver.extensions.ShapeExtension;\n")
    extension_anchor = "            new XInputExtension(this, opcode--)\n"
    if extension_anchor not in text:
        fail("XServer extension registration anchor not found.")
    if "new ShapeExtension(this, opcode--)" not in text:
        text = text.replace(extension_anchor,
                            "            new XInputExtension(this, opcode--),\n"
                            "            new ShapeExtension(this, opcode--)\n")
    if "new ShapeExtension(this, opcode--)" not in text:
        fail("X Server SHAPE extension registration was not installed.")
    write(server, text)

    window_source = dst / "xserver/Window.java"
    text = window_source.read_text(encoding="utf-8")
    hit_test_anchor = ("return localPoint[0] >= 0 && localPoint[1] >= 0 && "
                       "localPoint[0] <= width && localPoint[1] <= height;")
    if hit_test_anchor not in text:
        fail("Window.containsPoint hit-test anchor not found.")
    text = text.replace(hit_test_anchor,
                        "return com.winlator.xserver.extensions.ShapeExtension."
                        "containsInput(this, localPoint[0], localPoint[1]);")
    write(window_source, text)

    renderable_window = """package com.winlator.renderer;

import com.winlator.xserver.Window;
import com.winlator.xserver.extensions.ShapeExtension;

final class RenderableWindow {
    final com.winlator.xserver.Drawable content;
    short rootX;
    short rootY;
    final boolean transparent;
    final FullscreenTransformation fullscreenTransformation;
    final int[] clipRegion;

    RenderableWindow(Window window, int rootX, int rootY, boolean transparent,
                     FullscreenTransformation fullscreenTransformation) {
        this.content = window.getContent();
        this.rootX = (short)rootX;
        this.rootY = (short)rootY;
        this.transparent = transparent;
        this.fullscreenTransformation = fullscreenTransformation;
        this.clipRegion = ShapeExtension.getEffectiveClip(window);
    }
}
"""
    write(dst / "renderer/RenderableWindow.java", renderable_window)

    renderer = dst / "renderer/GLRenderer.java"
    text = renderer.read_text(encoding="utf-8")
    old_constructor = "new RenderableWindow(window.getContent(), x, y, transparent, fullscreenTransformation)"
    if old_constructor not in text:
        fail("GLRenderer fullscreen RenderableWindow constructor anchor not found.")
    text = text.replace(old_constructor,
                        "new RenderableWindow(window, x, y, transparent, fullscreenTransformation)")
    old_constructor = "new RenderableWindow(window.getContent(), x, y, transparent, null)"
    if old_constructor not in text:
        fail("GLRenderer normal RenderableWindow constructor anchor not found.")
    text = text.replace(old_constructor,
                        "new RenderableWindow(window, x, y, transparent, null)")

    text = text.replace(
        "    private final ArrayList<RenderableWindow> renderableWindows = new ArrayList<>();",
        "    private final ArrayList<RenderableWindow> renderableWindows = new ArrayList<>();\n"
        "    private volatile int renderableWindowCount;\n"
        "    private volatile float framesPerSecond;\n"
        "    private long fpsWindowStartNanos;\n"
        "    private int fpsWindowFrameCount;"
    )
    render_loop = """                if (!window.content.isOffscreenStorage()) {
                    renderWindowDrawable(window.content, window.rootX, window.rootY, window.transparent, window.fullscreenTransformation);
                }"""
    if render_loop not in text:
        fail("GLRenderer render-window loop anchor not found.")
    text = text.replace(render_loop,
                        """                if (!window.content.isOffscreenStorage()) {
                    renderWindowWithShape(window);
                }""")

    frame_rate_anchor = "    public void onDrawFrame(GL10 gl) {\n"
    if text.count(frame_rate_anchor) != 1:
        fail("GLRenderer frame callback anchor not found exactly once.")
    text = text.replace(frame_rate_anchor,
                        frame_rate_anchor + "        recordFrameRate();\n")

    method_anchor = "    private void renderWindows() {\n"
    if method_anchor not in text:
        fail("GLRenderer renderWindows method anchor not found.")
    shape_method = """    private void renderWindowWithShape(RenderableWindow window) {
        int[] clips = window.clipRegion;
        if (clips == null || clips.length < 4) return;

        boolean fullscreenWindow = window.fullscreenTransformation != null;
        int drawX = fullscreenWindow ? window.fullscreenTransformation.x : window.rootX;
        int drawY = fullscreenWindow ? window.fullscreenTransformation.y : window.rootY;
        int drawWidth = fullscreenWindow ? window.fullscreenTransformation.width : window.content.width;
        int drawHeight = fullscreenWindow ? window.fullscreenTransformation.height : window.content.height;
        float windowScaleX = drawWidth / (float)Math.max(1, window.content.width);
        float windowScaleY = drawHeight / (float)Math.max(1, window.content.height);

        boolean fullRectangle = clips.length == 4 && clips[0] == 0 && clips[1] == 0 &&
                clips[2] == window.content.width && clips[3] == window.content.height;
        if (fullRectangle) {
            renderWindowDrawable(window.content, window.rootX, window.rootY,
                    window.transparent, window.fullscreenTransformation);
            return;
        }

        float screenScaleX = fullscreen
                ? surfaceWidth / (float)xServer.screenInfo.width
                : viewTransformation.viewWidth / (float)xServer.screenInfo.width;
        float screenScaleY = fullscreen
                ? surfaceHeight / (float)xServer.screenInfo.height
                : viewTransformation.viewHeight / (float)xServer.screenInfo.height;
        int viewOffsetX = fullscreen ? 0 : viewTransformation.viewOffsetX;
        int viewOffsetY = fullscreen ? 0 : viewTransformation.viewOffsetY;

        GLES20.glEnable(GLES20.GL_SCISSOR_TEST);
        try {
            for (int i = 0; i + 3 < clips.length; i += 4) {
                int left = drawX + Math.round(clips[i] * windowScaleX);
                int top = drawY + Math.round(clips[i + 1] * windowScaleY);
                int width = Math.round(clips[i + 2] * windowScaleX);
                int height = Math.round(clips[i + 3] * windowScaleY);
                if (width <= 0 || height <= 0) continue;

                int scissorLeft = viewOffsetX + Math.round(left * screenScaleX);
                int scissorTop = viewOffsetY + Math.round(top * screenScaleY);
                int scissorWidth = Math.max(1, Math.round(width * screenScaleX));
                int scissorHeight = Math.max(1, Math.round(height * screenScaleY));
                int scissorBottom = surfaceHeight - scissorTop - scissorHeight;

                int clippedLeft = Math.max(0, scissorLeft);
                int clippedBottom = Math.max(0, scissorBottom);
                int clippedRight = Math.min(surfaceWidth, scissorLeft + scissorWidth);
                int clippedTop = Math.min(surfaceHeight, scissorBottom + scissorHeight);
                if (clippedRight <= clippedLeft || clippedTop <= clippedBottom) continue;

                GLES20.glScissor(clippedLeft, clippedBottom,
                        clippedRight - clippedLeft, clippedTop - clippedBottom);
                renderWindowDrawable(window.content, window.rootX, window.rootY,
                        window.transparent, window.fullscreenTransformation);
            }
        } finally {
            GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
        }
    }

"""
    text = text.replace(method_anchor, shape_method + method_anchor)

    scene_anchor = ("            collectRenderableWindows(xServer.windowManager.rootWindow, "
                    "xServer.windowManager.rootWindow.getX(), xServer.windowManager.rootWindow.getY());")
    if scene_anchor not in text:
        fail("GLRenderer updateScene traversal anchor not found.")
    text = text.replace(scene_anchor, scene_anchor + "\n            renderableWindowCount = renderableWindows.size();")
    getter_anchor = "    public void setCursorVisible(boolean cursorVisible) {\n"
    if getter_anchor not in text:
        fail("GLRenderer cursor API anchor not found.")
    frame_rate_methods = """    private void recordFrameRate() {
        long now = System.nanoTime();
        if (fpsWindowStartNanos == 0L) {
            fpsWindowStartNanos = now;
            fpsWindowFrameCount = 1;
            return;
        }
        fpsWindowFrameCount++;
        long elapsed = now - fpsWindowStartNanos;
        if (elapsed >= 1000000000L) {
            framesPerSecond = (float)(fpsWindowFrameCount * 1000000000.0 / elapsed);
            fpsWindowFrameCount = 0;
            fpsWindowStartNanos = now;
        }
    }

    public float getFramesPerSecond() {
        return framesPerSecond;
    }

"""
    text = text.replace(getter_anchor,
                        frame_rate_methods +
                        "    public int getRenderableWindowCount() { return renderableWindowCount; }\n\n" +
                        getter_anchor)
    write(renderer, text)

    # The NEX Vulkan probe owns GPU identification; the display bridge needs only
    # the EGL context-sharing entry point from the upstream helper.
    write(dst / "core/GPUHelper.java", """package com.winlator.core;

public abstract class GPUHelper {
    static {
        System.loadLibrary("nex_xserver");
    }
    public static native void setGlobalEGLContext();
    public static native long createOffscreenEGLContext(boolean sharedContext);
    public static native void destroyOffscreenEGLContext(long contextPtr);
}
""")
    write(dst / "xconnector/UnixSocketConfig.java", """package com.winlator.xconnector;

import java.io.File;

public final class UnixSocketConfig {
    public final String path;
    public UnixSocketConfig(String path) {
        if (path == null || !path.startsWith("/")) {
            throw new IllegalArgumentException("X11 socket path must be absolute.");
        }
        this.path = path;
        File parent = new File(path).getParentFile();
        if (parent == null || (!parent.isDirectory() && !parent.mkdirs())) {
            throw new IllegalStateException("Cannot create X11 socket directory.");
        }
        File socket = new File(path);
        if (socket.exists() && !socket.delete()) {
            throw new IllegalStateException("Cannot remove stale X11 socket.");
        }
    }
}
""")

    native_dst = repo / "android/winlator"
    if native_dst.exists():
        shutil.rmtree(native_dst)
    shutil.copytree(cpp, native_dst)
    for name in NATIVE_SOURCES:
        if not (native_dst / "src" / name).is_file():
            fail("Missing required native source: " + name)

    # GLXExtension loads the GLadio GLES renderer at class initialization.
    # Compile it into libnex_xserver.so rather than leaving its native bridge
    # as an unbuilt Winlator-only library.
    gladio_src = cpp.parent / "gladiorenderer"
    vortek_include_src = cpp.parent / "vortekrenderer" / "include"
    if not gladio_src.is_dir() or not vortek_include_src.is_dir():
        fail("Pinned GLadio renderer or Vortek headers are missing.")
    gladio_dst = repo / "android/gladiorenderer"
    if gladio_dst.exists():
        shutil.rmtree(gladio_dst)
    shutil.copytree(gladio_src, gladio_dst)
    vortek_dst = repo / "android/vortekrenderer"
    if vortek_dst.exists():
        shutil.rmtree(vortek_dst)
    (vortek_dst / "include").parent.mkdir(parents=True, exist_ok=True)
    shutil.copytree(vortek_include_src, vortek_dst / "include")

    # The pinned stb_dxt implementation calls memcpy but does not include
    # its declaration; modern Android Clang treats this as a hard C99 error.
    stb_dxt = gladio_dst / "include/stb_dxt.h"
    if not stb_dxt.is_file():
        fail("GLadio stb_dxt.h header is missing.")
    stb_text = stb_dxt.read_text(encoding="utf-8")
    if "#include <string.h>" not in stb_text:
        stb_dxt.write_text("#include <string.h>\n" + stb_text,
                           encoding="utf-8", newline="\n")

    for name in GLADIO_SOURCES:
        if not (gladio_dst / "src" / name).is_file():
            fail("Missing required GLadio source: " + name)
    if not (gladio_dst / "src/main.c").read_text(encoding="utf-8").count(
            "Java_com_winlator_xserver_extensions_GLXExtension_") == 4:
        fail("GLadio JNI bridge does not expose all four GLX entry points.")

    # Upstream time_utils.h uses clock_gettime/nanosleep but only includes sys/time.h.
    time_header = native_dst / "include/time_utils.h"
    time_text = time_header.read_text(encoding="utf-8")
    if "#include <time.h>" not in time_text:
        time_text = time_text.replace("#include <sys/time.h>",
                                      "#include <sys/time.h>\n#include <time.h>")
    write(time_header, time_text)

    string_header = native_dst / "include/string_utils.h"
    string_text = string_header.read_text(encoding="utf-8")
    if "#include <string.h>" not in string_text:
        string_text = string_text.replace("#define WINLATOR_STRING_UTILS_H",
                                          "#define WINLATOR_STRING_UTILS_H\n#include <string.h>")
    if "#include <stdlib.h>" not in string_text:
        string_text = string_text.replace("#define WINLATOR_STRING_UTILS_H",
                                          "#define WINLATOR_STRING_UTILS_H\n#include <stdlib.h>")
    write(string_header, string_text)

    cursor = upstream / "app/src/main/res/drawable-hdpi/cursor.png"
    if not cursor.is_file():
        fail("Upstream X11 cursor asset is missing.")
    cursor_dst = repo / "android-app/src/main/res/drawable-hdpi/cursor.png"
    cursor_dst.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(cursor, cursor_dst)

    license_source = upstream / "LICENSE"
    if not license_source.is_file():
        fail("Upstream LGPL license file is missing.")
    license_dst = repo / "android-app/src/main/assets/THIRD_PARTY_LICENSES/Winlator-App-LICENSE.txt"
    license_dst.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(license_source, license_dst)

    forbidden = ("com.winlator.XServerDisplayActivity",
                 "com.winlator.winhandler.WinHandler",
                 "com.winlator.contentdialog.DebugDialog")
    for path in dst.rglob("*.java"):
        source = path.read_text(encoding="utf-8")
        for token in forbidden:
            if token in source:
                fail(f"Unresolved Winlator host dependency {token} in {path}")
    glx_extension = dst / "xserver/extensions/GLXExtension.java"
    if not glx_extension.is_file() or 'System.loadLibrary("nex_xserver")' not in glx_extension.read_text(encoding="utf-8"):
        fail("GLXExtension is not configured to load the packaged NEX native library.")
    print("NEX X Server and GLX GLES renderer sources prepared from pinned Winlator-App commit " + PINNED_COMMIT)

if __name__ == "__main__":
    main()
