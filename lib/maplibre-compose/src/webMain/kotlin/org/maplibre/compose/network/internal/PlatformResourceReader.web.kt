package org.maplibre.compose.network.internal

import js.buffer.ArrayBuffer
import js.typedarrays.Uint8Array
import kotlin.js.JsAny
import kotlin.js.Promise
import kotlinx.coroutines.await
import org.maplibre.compose.internal.redactUrl

internal actual suspend fun readPlatformResourceBytes(url: String): ByteArray {
  val response =
    try {
      fetchResource(url).await<JsAny>()
    } catch (error: Throwable) {
      throw ResourceReadException(ResourceReadFailure.Unreadable, error)
    }
  val status = responseStatus(response)
  if (!responseOk(response)) {
    val failure =
      if (status == 404) ResourceReadFailure.NotFound else ResourceReadFailure.Unreadable
    throw ResourceReadException(
      failure,
      IllegalStateException("HTTP $status for ${redactUrl(url)}"),
    )
  }
  val buffer =
    try {
      responseArrayBuffer(response).await<ArrayBuffer>()
    } catch (error: Throwable) {
      throw ResourceReadException(ResourceReadFailure.Unreadable, error)
    }
  val view = Uint8Array(buffer)
  return ByteArray(view.length) { index -> uint8At(view, index).toByte() }
}

private fun fetchResource(url: String): Promise<JsAny> = js("fetch(url)")

private fun responseOk(response: JsAny): Boolean = js("Boolean(response.ok)")

private fun responseStatus(response: JsAny): Int = js("response.status | 0")

private fun responseArrayBuffer(response: JsAny): Promise<ArrayBuffer> =
  js("response.arrayBuffer()")

private fun uint8At(view: Uint8Array<*>, index: Int): Int = js("view[index] | 0")
