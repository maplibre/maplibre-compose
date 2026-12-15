package org.maplibre.compose.location.internal.windows

import java.awt.EventQueue
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.MemoryLayout.structLayout
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import org.maplibre.compose.location.LocationBackendAvailability
import org.maplibre.compose.location.isWindows

internal class SystemWindowsLocationClient : WindowsLocationClient {
  private val closed = AtomicBoolean()
  private val workerThread = arrayOfNulls<Thread>(1)
  private val executor: ExecutorService = Executors.newSingleThreadExecutor { action ->
    thread(start = false, isDaemon = true, name = "maplibre-compose-winrt-location") {
        val ownsInitialization = WinRt.initialize(WinRt.RO_INIT_MULTITHREADED)
        try {
          action.run()
        } finally {
          if (ownsInitialization) WinRt.uninitialize()
        }
      }
      .also { workerThread[0] = it }
  }
  private val sessions = ConcurrentHashMap.newKeySet<SystemWindowsLocationSession>()

  override val backendAvailability: LocationBackendAvailability =
    if (!isWindows(System.getProperty("os.name"))) {
      LocationBackendAvailability.Unsupported
    } else {
      try {
        blocking {
          createAppCapability().close()
          WinRt.activate(GeolocatorClass).use { inspectable ->
            WinRt.queryInterface(inspectable.value, GeolocatorIid).close()
          }
        }
        LocationBackendAvailability.Available
      } catch (error: Throwable) {
        LocationBackendAvailability.Misconfigured(error)
      }
    }

  override fun checkAccess(): WindowsAccessStatus {
    if (backendAvailability != LocationBackendAvailability.Available)
      return WindowsAccessStatus.Unknown
    return blocking(::checkAccessNative)
  }

  override fun observeAccess(onChanged: (WindowsAccessStatus) -> Unit): AutoCloseable {
    checkAvailable()
    return blocking {
      val capability = createAppCapability()
      val callback =
        WinRtEventCallback.create(AppCapabilityAccessChangedHandlerIid) { _, _ ->
          executeSafely(onFailure = { onChanged(WindowsAccessStatus.Unknown) }) {
            onChanged(checkAccessNative())
          }
        }
      try {
        val token = addEventHandler(capability.value, AppCapabilityAddAccessChanged, callback)
        val observationClosed = AtomicBoolean()
        AutoCloseable {
          if (!observationClosed.compareAndSet(false, true)) return@AutoCloseable
          blocking {
            try {
              removeEventHandler(capability.value, AppCapabilityRemoveAccessChanged, token)
            } finally {
              callback.close()
              capability.close()
            }
          }
        }
      } catch (error: Throwable) {
        callback.close()
        capability.close()
        throw error
      }
    }
  }

  override fun requestAccess(onCompleted: (WindowsAccessStatus) -> Unit) {
    checkAvailable()
    EventQueue.invokeLater {
      try {
        WinRt.inApartment(WinRt.RO_INIT_SINGLETHREADED) {
          val operation = requestAccessOperation()
          val completed = AtomicBoolean()
          lateinit var callback: WinRtAsyncCallback
          callback =
            WinRtAsyncCallback.create(GeolocationAccessCompletedHandlerIid) { _, status ->
              if (!completed.compareAndSet(false, true)) return@create
              executeCompletion(
                onFailure = {
                  if (!closed.get()) onCompleted(WindowsAccessStatus.Unknown)
                },
              ) {
                try {
                  if (status == AsyncCompleted) {
                    WinRt.intResult(operation.value, AsyncOperationGetResults)
                    if (!closed.get()) onCompleted(checkAccessNative())
                  } else if (!closed.get()) {
                    onCompleted(WindowsAccessStatus.Unknown)
                  }
                } finally {
                  operation.close()
                  callback.close()
                }
              }
            }
          try {
            WinRt.callHresult(
              operation.value,
              AsyncOperationPutCompleted,
              FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS),
              callback.segment,
            )
          } catch (error: Throwable) {
            callback.close()
            operation.close()
            throw error
          }
        }
      } catch (_: Throwable) {
        onCompleted(WindowsAccessStatus.Unknown)
      }
    }
  }

  override fun createSession(
    configuration: WindowsLocationConfiguration,
    listener: WindowsLocationListener,
  ): AutoCloseable {
    checkAvailable()
    val session = blocking {
      SystemWindowsLocationSession.create(this, configuration, listener).also { sessions += it }
    }
    return AutoCloseable { session.close() }
  }

  @Synchronized
  override fun close() {
    if (closed.get()) return
    sessions.toList().forEach {
      val _ = runCatching(it::close)
    }
    closed.set(true)
    executor.shutdown()
  }

  internal fun removeSession(session: SystemWindowsLocationSession) {
    sessions.remove(session)
  }

  internal fun executeSafely(onFailure: (Throwable) -> Unit, action: () -> Unit): Boolean {
    if (closed.get()) return false
    return try {
      executor.execute {
        try {
          action()
        } catch (error: Throwable) {
          onFailure(error)
        }
      }
      true
    } catch (_: RejectedExecutionException) {
      false
    }
  }

  private fun executeCompletion(onFailure: (Throwable) -> Unit, action: () -> Unit) {
    val task = Runnable {
      try {
        action()
      } catch (error: Throwable) {
        onFailure(error)
      }
    }
    try {
      executor.execute(task)
    } catch (_: RejectedExecutionException) {
      thread(isDaemon = true, name = "maplibre-compose-winrt-location-cleanup") {
        WinRt.inApartment { task.run() }
      }
    }
  }

  internal fun <T> blocking(action: () -> T): T {
    check(!closed.get()) { "The Windows location client is closed" }
    if (Thread.currentThread() === workerThread[0]) return action()
    return executor.submit(Callable(action)).get()
  }

  private fun checkAccessNative(): WindowsAccessStatus =
    createAppCapability().use { capability ->
      when (WinRt.intResult(capability.value, AppCapabilityCheckAccess)) {
        0 -> WindowsAccessStatus.DeniedBySystem
        1 -> WindowsAccessStatus.NotDeclared
        2 -> WindowsAccessStatus.DeniedByUser
        3 -> WindowsAccessStatus.UserPromptRequired
        4 -> WindowsAccessStatus.Allowed
        else -> WindowsAccessStatus.Unknown
      }
    }

  private fun createAppCapability(): ComPtr =
    WinRt.activationFactory(AppCapabilityClass, AppCapabilityStaticsIid).use { factory ->
      WinRtHString.create("location").use { location ->
        Arena.ofConfined().use { arena ->
          val output = arena.allocate(ADDRESS)
          WinRt.callHresult(
            factory.value,
            AppCapabilityCreate,
            FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS),
            location.segment(),
            output,
          )
          ComPtr(output.get(ADDRESS, 0))
        }
      }
    }

  private fun requestAccessOperation(): ComPtr =
    WinRt.activationFactory(GeolocatorClass, GeolocatorStaticsIid).use { factory ->
      WinRt.pointerResult(factory.value, GeolocatorRequestAccess)
    }

  private fun checkAvailable() {
    check(backendAvailability == LocationBackendAvailability.Available) {
      "Windows Runtime geolocation is unavailable: $backendAvailability"
    }
  }
}

internal class SystemWindowsLocationSession
private constructor(
  private val client: SystemWindowsLocationClient,
  private val geolocator: ComPtr,
  private val positionCallback: WinRtEventCallback,
  private val positionToken: Long,
  private val statusCallback: WinRtEventCallback,
  private val statusToken: Long,
) : AutoCloseable {
  private val closed = AtomicBoolean()

  override fun close() {
    if (!closed.compareAndSet(false, true)) return
    client.blocking {
      try {
        removeEventHandler(geolocator.value, GeolocatorRemovePositionChanged, positionToken)
      } finally {
        try {
          removeEventHandler(geolocator.value, GeolocatorRemoveStatusChanged, statusToken)
        } finally {
          positionCallback.close()
          statusCallback.close()
          geolocator.close()
          client.removeSession(this)
        }
      }
    }
  }

  companion object {
    fun create(
      client: SystemWindowsLocationClient,
      configuration: WindowsLocationConfiguration,
      listener: WindowsLocationListener,
    ): SystemWindowsLocationSession {
      val inspectable = WinRt.activate(GeolocatorClass)
      val geolocator =
        try {
          WinRt.queryInterface(inspectable.value, GeolocatorIid)
        } finally {
          inspectable.close()
        }
      var positionCallback: WinRtEventCallback? = null
      var statusCallback: WinRtEventCallback? = null
      var positionToken: Long? = null
      var statusToken: Long? = null
      try {
        configureGeolocator(geolocator, configuration)
        positionCallback =
          WinRtEventCallback.create(PositionChangedHandlerIid) { _, arguments ->
            WinRt.addRef(arguments)
            val ownedArguments = ComPtr(arguments)
            if (
              !client.executeSafely(listener::onFailure) {
                ownedArguments.use { listener.onPosition(readPosition(it.value)) }
              }
            ) {
              ownedArguments.close()
            }
          }
        positionToken =
          addEventHandler(geolocator.value, GeolocatorAddPositionChanged, positionCallback)
        statusCallback =
          WinRtEventCallback.create(StatusChangedHandlerIid) { _, arguments ->
            WinRt.addRef(arguments)
            val ownedArguments = ComPtr(arguments)
            if (
              !client.executeSafely(listener::onFailure) {
                ownedArguments.use { listener.onStatus(readStatus(it.value)) }
              }
            ) {
              ownedArguments.close()
            }
          }
        statusToken = addEventHandler(geolocator.value, GeolocatorAddStatusChanged, statusCallback)
        listener.onStatus(readPositionStatus(WinRt.intResult(geolocator.value, GeolocatorStatus)))
        return SystemWindowsLocationSession(
          client,
          geolocator,
          positionCallback,
          positionToken,
          statusCallback,
          statusToken,
        )
      } catch (error: Throwable) {
        if (statusToken != null) {
          val _ = runCatching {
            removeEventHandler(geolocator.value, GeolocatorRemoveStatusChanged, statusToken)
          }
        }
        if (positionToken != null) {
          val _ = runCatching {
            removeEventHandler(geolocator.value, GeolocatorRemovePositionChanged, positionToken)
          }
        }
        statusCallback?.close()
        positionCallback?.close()
        geolocator.close()
        throw error
      }
    }
  }
}

private fun configureGeolocator(
  geolocator: ComPtr,
  configuration: WindowsLocationConfiguration,
) {
  WinRt.activationFactory(PropertyValueClass, PropertyValueStaticsIid).use { factory ->
    Arena.ofConfined().use { arena ->
      val boxedOutput = arena.allocate(ADDRESS)
      WinRt.callHresult(
        factory.value,
        PropertyValueCreateUInt32,
        FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, ADDRESS),
        configuration.desiredAccuracyMeters,
        boxedOutput,
      )
      ComPtr(boxedOutput.get(ADDRESS, 0)).use { boxed ->
        WinRt.queryInterface(boxed.value, ReferenceUInt32Iid).use { reference ->
          geolocator.queryInterface(GeolocatorScalarAccuracyIid).use { scalarAccuracy ->
            WinRt.callHresult(
              scalarAccuracy.value,
              GeolocatorScalarPutAccuracy,
              FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS),
              reference.value,
            )
          }
        }
      }
    }
  }
  WinRt.callHresult(
    geolocator.value,
    GeolocatorPutReportInterval,
    FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT),
    configuration.reportIntervalMilliseconds,
  )
}

private fun readPosition(arguments: MemorySegment): WindowsLocationMeasurement =
  WinRt.queryInterface(arguments, PositionChangedArgsIid).use { typedArguments ->
    WinRt.pointerResult(typedArguments.value, PositionChangedArgsPosition).use { position ->
      WinRt.queryInterface(position.value, GeopositionIid).use { typedPosition ->
        WinRt.pointerResult(typedPosition.value, GeopositionCoordinate).use { coordinate ->
          WinRt.queryInterface(coordinate.value, GeocoordinateIid).use { typedCoordinate ->
            WindowsLocationMeasurement(
              latitude = WinRt.doubleResult(typedCoordinate.value, GeocoordinateLatitude),
              longitude = WinRt.doubleResult(typedCoordinate.value, GeocoordinateLongitude),
              altitudeMeters = readOptionalDouble(typedCoordinate.value, GeocoordinateAltitude),
              horizontalAccuracyMeters =
                WinRt.doubleResult(typedCoordinate.value, GeocoordinateAccuracy),
              verticalAccuracyMeters =
                readOptionalDouble(typedCoordinate.value, GeocoordinateAltitudeAccuracy),
              headingDegrees = readOptionalDouble(typedCoordinate.value, GeocoordinateHeading),
              speedMetersPerSecond = readOptionalDouble(typedCoordinate.value, GeocoordinateSpeed),
              windowsTimestampTicks =
                WinRt.longResult(typedCoordinate.value, GeocoordinateTimestamp),
            )
          }
        }
      }
    }
  }

private fun readOptionalDouble(instance: MemorySegment, slot: Int): Double? =
  WinRt.nullablePointerResult(instance, slot)?.use { reference ->
    WinRt.doubleResult(reference.value, ReferenceValue)
  }

private fun readStatus(arguments: MemorySegment): WindowsPositionStatus =
  WinRt.queryInterface(arguments, StatusChangedArgsIid).use { typedArguments ->
    readPositionStatus(WinRt.intResult(typedArguments.value, StatusChangedArgsStatus))
  }

private fun readPositionStatus(status: Int): WindowsPositionStatus =
  when (status) {
    0 -> WindowsPositionStatus.Ready
    1 -> WindowsPositionStatus.Initializing
    2 -> WindowsPositionStatus.NoData
    3 -> WindowsPositionStatus.Disabled
    4 -> WindowsPositionStatus.NotInitialized
    5 -> WindowsPositionStatus.NotAvailable
    else -> WindowsPositionStatus.Unknown
  }

private fun addEventHandler(
  instance: MemorySegment,
  slot: Int,
  callback: WinRtEventCallback,
): Long =
  Arena.ofConfined().use { arena ->
    val token = arena.allocate(JAVA_LONG)
    WinRt.callHresult(
      instance,
      slot,
      FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS),
      callback.segment,
      token,
    )
    token.get(JAVA_LONG, 0)
  }

private fun removeEventHandler(instance: MemorySegment, slot: Int, token: Long) {
  Arena.ofConfined().use { arena ->
    val nativeToken = arena.allocate(EventRegistrationToken)
    nativeToken.set(JAVA_LONG, 0, token)
    WinRt.callHresult(
      instance,
      slot,
      FunctionDescriptor.of(JAVA_INT, ADDRESS, EventRegistrationToken),
      nativeToken,
    )
  }
}

private val EventRegistrationToken = structLayout(JAVA_LONG)

private const val AppCapabilityClass =
  "Windows.Security.Authorization.AppCapabilityAccess.AppCapability"
private const val GeolocatorClass = "Windows.Devices.Geolocation.Geolocator"
private const val PropertyValueClass = "Windows.Foundation.PropertyValue"

private const val AppCapabilityStaticsIid = "7c353e2a-46ee-44e5-af3d-6ad3fc49bd22"
private const val GeolocatorIid = "a9c3bf62-4524-4989-8aa9-de019d2e551f"
private const val GeolocatorStaticsIid = "9a8e7571-2df5-4591-9f87-eb5fd894e9b7"
private const val GeolocatorScalarAccuracyIid = "96f5d3c1-b80f-460a-994d-a96c47a51aa4"
private const val PropertyValueStaticsIid = "629bdbc8-d932-4ff4-96b9-8d96c5c1e858"
private const val ReferenceUInt32Iid = "513ef3af-e784-5325-a91e-97c2b8111cf3"
private const val PositionChangedArgsIid = "37859ce5-9d1e-46c5-bf3b-6ad8cac1a093"
private const val StatusChangedArgsIid = "3453d2da-8c93-4111-a205-9aecfc9be5c0"
private const val GeopositionIid = "c18d0454-7d41-4ff7-a957-9dffb4ef7f5b"
private const val GeocoordinateIid = "ee21a3aa-976a-4c70-803d-083ea55bcbc4"
private const val AppCapabilityAccessChangedHandlerIid = "6d923c95-7b83-5f59-8883-f44175284898"
private const val PositionChangedHandlerIid = "df3c6164-4e7b-5e8e-9a7e-13da059dec1e"
private const val StatusChangedHandlerIid = "97fcf582-de6b-5cd3-9690-e2ecbb66da4d"
private const val GeolocationAccessCompletedHandlerIid = "f3524c93-e5c7-5b88-bedb-d3e637cff271"

private const val AppCapabilityCreate = 8
private const val AppCapabilityCheckAccess = 9
private const val AppCapabilityAddAccessChanged = 10
private const val AppCapabilityRemoveAccessChanged = 11
private const val GeolocatorRequestAccess = 6
private const val AsyncOperationPutCompleted = 6
private const val AsyncOperationGetResults = 8
private const val AsyncCompleted = 1
private const val PropertyValueCreateUInt32 = 11
private const val GeolocatorScalarPutAccuracy = 7
private const val GeolocatorPutReportInterval = 11
private const val GeolocatorStatus = 12
private const val GeolocatorAddPositionChanged = 15
private const val GeolocatorRemovePositionChanged = 16
private const val GeolocatorAddStatusChanged = 17
private const val GeolocatorRemoveStatusChanged = 18
private const val PositionChangedArgsPosition = 6
private const val StatusChangedArgsStatus = 6
private const val GeopositionCoordinate = 6
private const val GeocoordinateLatitude = 6
private const val GeocoordinateLongitude = 7
private const val GeocoordinateAltitude = 8
private const val GeocoordinateAccuracy = 9
private const val GeocoordinateAltitudeAccuracy = 10
private const val GeocoordinateHeading = 11
private const val GeocoordinateSpeed = 12
private const val GeocoordinateTimestamp = 13
private const val ReferenceValue = 6
