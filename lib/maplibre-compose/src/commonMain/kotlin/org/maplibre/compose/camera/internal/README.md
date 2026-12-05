# Camera input lifetime

Built-in controls pass input to MapLibre Native's gesture recognizer, which
moves the camera. A gesture holds one camera token from when the recognizer
takes it until its end. A pointer held below drag slop does not reserve the
camera; crossing slop interrupts the then-current camera motion. Pan, zoom,
rotation, and pitch can share that token. The parts in the recognizer's camera
events start each component's `onStart` once per gesture.

`CameraInputAuthority` coordinates input with programmatic camera changes and
map attachment changes. Tokens and commands run on main. Changing callbacks
alone preserves input; changing camera settings cancels it.

Commands check their authority before they start. Starting a command can stop an
earlier transition or report state, invoking callbacks that replace it again.
`runCameraCommand` checks before and after that activation step. These checks
have different purposes and cannot be replaced with one check at recognition
time.

Finishing stops new commands. Cancellation revokes the token. Completion means
MapLibre Native has processed the finish: the map awaits the END completion and
drains events inline on main. Coroutine cleanup must not publish an early finish
while camera events are still queued.

A gesture's end carries the release velocities and the snaps of the parts the
input changed. The END delta sends them, and MapLibre Native runs the momentum:
the token stays active, so the camera keeps reporting a gesture, until the
delta's end handler reports that the momentum ended. Newer input, a camera
command, or a settings change stops the momentum, and the speed it still had
joins the next release that goes the same way.

Two counters distinguish camera replacement from newer input. A programmatic
camera command becomes stale when another camera operation replaces it. A
delayed click's camera response also becomes stale after accepted input that
does not move the camera. That input still allows the click callback to be
delivered; it only prevents an old asynchronous click query from unexpectedly
zooming the map.
