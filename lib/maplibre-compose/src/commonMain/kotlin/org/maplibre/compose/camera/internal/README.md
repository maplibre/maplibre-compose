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

MapLibre Native's gesture recognizer owns release momentum, glide timing, and
single/double-tap disambiguation. A newer input, programmatic camera command, or
settings change revokes the current token and cancels any in-flight gesture or
programmatic transition.
