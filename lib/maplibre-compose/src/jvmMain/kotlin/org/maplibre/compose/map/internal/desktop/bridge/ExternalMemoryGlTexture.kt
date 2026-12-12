package org.maplibre.compose.map.internal.desktop.bridge

import org.lwjgl.opengl.EXTMemoryObject.GL_DEDICATED_MEMORY_OBJECT_EXT
import org.lwjgl.opengl.EXTMemoryObject.GL_OPTIMAL_TILING_EXT
import org.lwjgl.opengl.EXTMemoryObject.GL_TEXTURE_TILING_EXT
import org.lwjgl.opengl.EXTMemoryObject.glCreateMemoryObjectsEXT
import org.lwjgl.opengl.EXTMemoryObject.glDeleteMemoryObjectsEXT
import org.lwjgl.opengl.EXTMemoryObject.glMemoryObjectParameteriEXT
import org.lwjgl.opengl.EXTMemoryObject.glTexStorageMem2DEXT
import org.lwjgl.opengl.GL11.GL_FALSE
import org.lwjgl.opengl.GL11.GL_LINEAR
import org.lwjgl.opengl.GL11.GL_NO_ERROR
import org.lwjgl.opengl.GL11.GL_RGBA8
import org.lwjgl.opengl.GL11.GL_TEXTURE_2D
import org.lwjgl.opengl.GL11.GL_TEXTURE_MAG_FILTER
import org.lwjgl.opengl.GL11.GL_TEXTURE_MIN_FILTER
import org.lwjgl.opengl.GL11.GL_TEXTURE_WRAP_S
import org.lwjgl.opengl.GL11.GL_TEXTURE_WRAP_T
import org.lwjgl.opengl.GL11.GL_TRUE
import org.lwjgl.opengl.GL11.glBindTexture
import org.lwjgl.opengl.GL11.glDeleteTextures
import org.lwjgl.opengl.GL11.glFinish
import org.lwjgl.opengl.GL11.glGenTextures
import org.lwjgl.opengl.GL11.glGetError
import org.lwjgl.opengl.GL11.glTexParameteri
import org.lwjgl.opengl.GL12.GL_CLAMP_TO_EDGE
import org.maplibre.compose.map.internal.MapExtent

/** Raised when the importing context made no texture on memory it had accepted. */
internal class ExternalTextureStorageException(message: String) : IllegalStateException(message)

/**
 * An RGBA8 GL texture backed by memory another API allocated, imported through
 * `GL_EXT_memory_object`. Every call runs with the importing context current.
 */
internal class ExternalMemoryGlTexture {
  private var memoryObject = 0

  /** The GL name of the texture, or 0 before [import] and after [delete] or [abandon]. */
  var textureName: Int = 0
    private set

  /** Whether this holds no GL names to delete. */
  val isEmpty: Boolean
    get() = textureName == 0 && memoryObject == 0

  /**
   * Creates a memory object, fills it with [importMemory], and creates a texture of [extent] on it.
   * [importMemory] must check its own GL errors, so that it alone knows whether the import took
   * ownership of the memory handle. On failure, deletes whatever this created and rethrows.
   */
  fun import(
    extent: MapExtent,
    dedicated: Boolean = true,
    importMemory: (memoryObject: Int) -> Unit,
  ) {
    try {
      // The context's error flag is sticky and may hold errors from earlier users. Clear it so that
      // every error checked below is ours.
      clearGlErrors()
      memoryObject = glCreateMemoryObjectsEXT()
      glMemoryObjectParameteriEXT(
        memoryObject,
        GL_DEDICATED_MEMORY_OBJECT_EXT,
        if (dedicated) GL_TRUE else GL_FALSE,
      )
      checkGl("glMemoryObjectParameteriEXT")
      importMemory(memoryObject)

      textureName = glGenTextures()
      glBindTexture(GL_TEXTURE_2D, textureName)
      glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
      glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
      glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
      glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
      glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_TILING_EXT, GL_OPTIMAL_TILING_EXT)
      glTexStorageMem2DEXT(
        GL_TEXTURE_2D,
        1,
        GL_RGBA8,
        extent.physicalWidth,
        extent.physicalHeight,
        memoryObject,
        0,
      )
      val storageError = glGetError()
      glBindTexture(GL_TEXTURE_2D, 0)
      if (storageError != GL_NO_ERROR) {
        throw ExternalTextureStorageException(
          "glTexStorageMem2DEXT failed with GL error 0x${storageError.toString(16)}",
        )
      }
    } catch (error: RuntimeException) {
      runCatching(::delete).exceptionOrNull()?.let(error::addSuppressed)
      throw error
    }
  }

  /** Waits for the GPU, then deletes the texture and its memory object. */
  fun delete() {
    if (isEmpty) return
    glFinish()
    if (textureName != 0) {
      glDeleteTextures(textureName)
      textureName = 0
    }
    if (memoryObject != 0) {
      glDeleteMemoryObjectsEXT(memoryObject)
      memoryObject = 0
    }
  }

  /** Forgets names allocated by a lost context, which the replacement context must not delete. */
  fun abandon() {
    textureName = 0
    memoryObject = 0
  }
}
