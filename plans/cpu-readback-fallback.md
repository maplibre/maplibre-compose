# CPU readback fallback for the desktop map

Answers [#1945](https://github.com/maplibre/maplibre-compose/issues/1945).

## What and why

On desktop the map and Compose share GPU memory: MapLibre renders into a texture
that Compose's own graphics context samples, with no copy. That bridge needs
three things to line up: Compose draws with the renderer the host was built for,
both sides run on the same GPU, and the drivers can open each other's memory.
When one of them is missing the map stays blank.

Cases seen so far:

- Linux, OpenGL driver without `GL_EXT_memory_object` or
  `GL_EXT_memory_object_fd` (Mesa v3d on a Raspberry Pi 5).
- Linux, an OpenGL driver that has the extensions and still refuses the import
  (Mesa llvmpipe).
- Linux, OpenGL on a GPU that has no Vulkan driver.
- Linux and Windows, Skiko on its software renderer, or on Windows on OpenGL
  after Direct3D failed.
- Windows, the Direct3D 12 adapter has no Vulkan driver while another GPU does.
- Windows, a Vulkan driver that opens the Direct3D 12 resource but has no memory
  type to bind it (Mesa Dozen).

In all of them Vulkan itself works. So when the bridge is unavailable, MapLibre
renders into a texture of its own, each completed frame is read back into system
memory, and Compose draws it as a Skia raster image. That works on every Skiko
renderer. One warning is logged per map when this happens.

## Design

**Where a bridge fails.** Since the move to MapLibre Native FFI's exported
rings, a Linux Vulkan host no longer owns a Vulkan device. It learns that it
cannot share memory in three places, all within its first frame:

| Case                                                             | Where it shows                                                                | Typed by                                                               |
| ---------------------------------------------------------------- | ----------------------------------------------------------------------------- | ---------------------------------------------------------------------- |
| Compose draws with another renderer                              | `acquireFrame`, in `SkikoReflection.requireRenderer`                          | us, at the throw                                                       |
| No Vulkan device on the window's GPU (Linux)                     | attaching the render session: `GpuDeviceHandle.create` fails with `NOT_FOUND` | FFI raises it; `wrapTargetDevice` turns that status into the exception |
| OpenGL lacks the memory object extensions, or refuses the import | `completeProducerAccess`, importing the first frame                           | us, in `LinuxVulkanExportedMapHost.importFrame`                        |
| No Vulkan device for the Direct3D 12 resource (Windows)          | `acquireFrame`, in `VulkanDevice.create`                                      | us, at the throw                                                       |
| No memory type for the Direct3D 12 resource (Windows)            | `acquireFrame`, in `VulkanImage`                                              | us, at the throw                                                       |

Each raises `BridgeUnavailableException`. The Windows host still allocates the
shared texture and imports it with its own Vulkan device, so its two cases are
where they were.

**Decision.** `FallbackMapHost` wraps the host that
`DesktopMapPresentationHostImpl` creates for a Vulkan map. Until that host has
completed one frame, a `BridgeUnavailableException` from acquiring the frame,
rendering it, or completing it closes the host and continues with
`ReadbackMapHost`. Any other failure is reported as before, and a host that has
completed a frame is never replaced. A failure while rendering has to reach the
surface, which rebuilds its render session and draws the next frame through the
fallback; the other two are absorbed.

**Renderer thread.** The session is offered its surface, and runs work on the
host's renderer thread, before the first frame. The readback host therefore
takes over the replaced host's thread instead of starting its own.

**Readback.** The producer is FFI's own: the readback host hands out a
`ReadbackTarget`, which the render session attaches as an offscreen target on a
device MapLibre picks, and after each completed frame the session calls
`MapHandle.readTexture()`. That is what the snapshotter already uses, and it
keeps Vulkan devices, images, and copies out of the host, as the exported rings
did for the shared path. A host-side Vulkan image with its own
`vkCmdCopyImageToBuffer` was the alternative; it is some 500 lines the library
would have to maintain against drivers.

**Present.** The host wraps the returned bytes (RGBA, premultiplied, top row
first) in an immutable Skia image and `draw` draws the latest one with
`drawImageRect`. It needs neither Compose's graphics context nor its render
lock. Each frame gets its own image because Skiko records the draw on the event
thread and, with Direct3D or Metal, replays it later on another one. Compose
redrawing without a new map frame reuses the image; nothing is copied again.

**Cost.** Each map frame costs FFI's GPU-to-memory copy, one copy of width x
height x 4 bytes into the Skia image, and on a GPU-backed Compose renderer
Skia's upload of it. The calling thread waits for the readback.

## Limits

- Only Vulkan maps fall back. A map that asks for the OpenGL backend fails as
  before.
- macOS is unchanged: its Metal maps have shown none of these failures.
- The decision is made once, on the first frame. If Skiko changes renderer after
  the map has drawn, the map does not move to the readback.
- A host built with one of the `DesktopMapPresentationHost` factories cannot
  tell that Compose draws with another renderer, so it falls back only for the
  driver cases.
- A machine with no usable Vulkan device still gets no map.
