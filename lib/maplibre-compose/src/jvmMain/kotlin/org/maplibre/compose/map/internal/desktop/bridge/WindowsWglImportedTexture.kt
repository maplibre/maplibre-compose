package org.maplibre.compose.map.internal.desktop.bridge

import org.lwjgl.opengl.EXTMemoryObjectWin32.GL_HANDLE_TYPE_D3D11_IMAGE_EXT
import org.lwjgl.opengl.EXTMemoryObjectWin32.GL_HANDLE_TYPE_D3D12_RESOURCE_EXT
import org.lwjgl.opengl.EXTMemoryObjectWin32.glImportMemoryWin32HandleEXT
import org.lwjgl.opengl.GL11.GL_TEXTURE_2D
import org.maplibre.compose.map.internal.MapExtent
import org.maplibre.compose.map.internal.OpenGlTextureTarget

internal class WindowsWglImportedTexture
private constructor(
  private val context: WindowsWglContext,
  private val sharedHandle: Long,
  private val extent: MapExtent,
  private val d3d11: Boolean,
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
      checkGl("glImportMemoryWin32HandleEXT")
    }
  }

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
    ): WindowsWglImportedTexture =
      WindowsWglImportedTexture(context, sharedHandle, extent, d3d11).apply { create() }
  }
}
