/**
 * Keyframes for a camera that zooms about the center of a 320 × 240 map
 * diagram through `scales`, pausing at each one. Each zoom step eases in and
 * out in zoom levels, the base-2 logarithm of the scale, the way MapLibre
 * animates the camera. Sampling the curve lets every animated element share
 * the same keyframes.
 */
export function zoomMotion({
  scales,
  edgeHold,
  middleHold,
  zoomTime,
  samples = 12,
}: {
  scales: number[];
  /** Milliseconds at the first and last scale. */
  edgeHold: number;
  /** Milliseconds at each scale in between. */
  middleHold: number;
  /** Milliseconds for each zoom step. */
  zoomTime: number;
  samples?: number;
}) {
  const steps = scales.slice(1).map((to, i) => ({
    from: scales[i]!,
    to,
    start: edgeHold + i * (zoomTime + middleHold),
  }));
  const duration =
    2 * edgeHold + steps.length * zoomTime + (steps.length - 1) * middleHold;
  const stops = [
    { offset: 0, scale: scales[0]! },
    ...steps.flatMap(({ from, to, start }) =>
      Array.from({ length: samples + 1 }, (_, i) => ({
        offset: (start + (zoomTime * i) / samples) / duration,
        scale: from * (to / from) ** ease(i / samples),
      })),
    ),
    { offset: 1, scale: scales.at(-1)! },
  ];
  /** The offset halfway through each zoom step. */
  const midpoints = steps.map(({ start }) => (start + zoomTime / 2) / duration);
  return { duration, stops, midpoints };
}

/** Scales a 320 × 240 map diagram about its center. */
export const zoomTransform = (scale: number) =>
  `translate(${160 * (1 - scale)}px, ${120 * (1 - scale)}px) scale(${scale})`;

const ease = (t: number) => (t < 0.5 ? 4 * t ** 3 : 1 - (-2 * t + 2) ** 3 / 2);
