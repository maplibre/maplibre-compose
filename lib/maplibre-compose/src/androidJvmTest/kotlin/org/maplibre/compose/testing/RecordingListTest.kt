package org.maplibre.compose.testing

import java.util.concurrent.CyclicBarrier
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RecordingListTest {
  @Test
  fun iterators_survive_concurrent_appends() {
    val list = RecordingList<Int>()
    val stop = AtomicBoolean(false)
    val writerStarted = CyclicBarrier(2)
    val writer = thread {
      writerStarted.await()
      var value = 0
      while (!stop.get() && value < 50_000) {
        list += value++
      }
    }
    try {
      writerStarted.await()
      while (writer.isAlive) {
        val snapshot = list.toList()
        val _ = list.count { it >= 0 }
        if (snapshot.isNotEmpty()) {
          assertTrue(list.contains(snapshot.first()))
        }
      }
    } finally {
      stop.set(true)
      writer.join()
    }
  }

  @Test
  fun iterators_keep_their_snapshot_after_appending_and_clearing() {
    val list = RecordingList<Int>()
    list += 1
    list += 2
    val iterator = list.iterator()
    val listIterator = list.listIterator(1)

    list += 3
    list.clear()

    assertEquals(listOf(1, 2), iterator.asSequence().toList())
    assertEquals(2, listIterator.next())
    assertEquals(emptyList(), list.toList())
  }
}
