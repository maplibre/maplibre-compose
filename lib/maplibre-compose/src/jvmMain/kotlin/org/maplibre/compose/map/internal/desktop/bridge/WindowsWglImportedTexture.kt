package org.maplibre.compose.map.internal.desktop.bridge

import org.lwjgl.opengl.EXTMemoryObjectWin32.GL_HANDLE_TYPE_D3D11_IMAGE_EXT
import org.lwjgl.opengl.EXTMemoryObjectWin32.GL_HANDLE_TYPE_D3D12_RESOURCE_EXT
import org.lwjgl.opengl.EXTMemoryObjectWin32.GL_HANDLE_TYPE_OPAQUE_WIN32_EXT
import org.lwjgl.opengl.EXTMemoryObjectWin32.glImportMemoryWin32HandleEXT
import org.lwjgl.opengl.GL11.GL_INVALID_ENUM
import org.lwjgl.opengl.GL11.GL_TEXTURE_2D
import org.lwjgl.opengl.GL11.GL_VENDOR
import org.lwjgl.opengl.GL11.glGetError
import org.lwjgl.opengl.GL11.glGetString
import org.maplibre.compose.map.internal.MapExtent
import org.maplibre.compose.map.internal.OpenGlTextureTarget

/**
 * Intel's OpenGL driver can advertise `GL_EXT_memory_object_win32` yet reject the Direct3D 12
 * handle type with `GL_INVALID_ENUM`. It imports the same handle as an opaque one, given the real
 * size of the memory: the driver crashed when the size was 0.
 */
internal class WindowsWglImportedTexture
private constructor(
  private val context: WindowsWglContext,
  private val sharedHandle: Long,
  private val extent: MapExtent,
  private val d3d11: Boolean,
  private val allocationSize: Long,
) : ImportedMapTexture {
  private val texture = ExternalMemoryGlTexture()

  override fun target(generation: Long): OpenGlTextureTarget =
    OpenGlTextureTarget(
      context = context.descriptor,
      textureName = texture.textureName,
      textureTarget = GL_TEXTURE_2D,
      makeContextCurrent = { context.makeCurrent() },
      extent = extent,
      generation = generation,
    )

  private fun create() {
    context.makeCurrent()
    val capabilities = ensureCapabilities()
    check(capabilities.GL_EXT_memory_object) {
      "Windows WGL context does not expose GL_EXT_memory_object"
    }
    check(capabilities.GL_EXT_memory_object_win32) {
      "Windows WGL context does not expose GL_EXT_memory_object_win32"
    }
    texture.import(extent) { memoryObject ->
      glImportMemoryWin32HandleEXT(
        memoryObject,
        0L,
        if (d3d11) GL_HANDLE_TYPE_D3D11_IMAGE_EXT else GL_HANDLE_TYPE_D3D12_RESOURCE_EXT,
        sharedHandle,
      )
      val error = glGetError()
      if (error == GL_INVALID_ENUM && allocationSize > 0L && isIntel()) {
        glImportMemoryWin32HandleEXT(
          memoryObject,
          allocationSize,
          GL_HANDLE_TYPE_OPAQUE_WIN32_EXT,
          sharedHandle,
        )
        checkGl("glImportMemoryWin32HandleEXT(GL_HANDLE_TYPE_OPAQUE_WIN32_EXT)")
      } else {
        checkGl("glImportMemoryWin32HandleEXT", error)
      }
    }
  }

  private fun isIntel() = glGetString(GL_VENDOR).orEmpty().contains("Intel", ignoreCase = true)

  override fun close() {
    context.makeCurrent()
    texture.delete()
  }

  companion object {
    fun create(
      context: WindowsWglContext,
      sharedHandle: Long,
      extent: MapExtent,
      d3d11: Boolean = false,
      allocationSize: Long = 0L,
    ): WindowsWglImportedTexture =
      WindowsWglImportedTexture(context, sharedHandle, extent, d3d11, allocationSize).apply {
        create()
      }
  }
}
