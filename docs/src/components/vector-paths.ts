/**
 * Extracts `<path>` elements from an Android vector drawable XML string as
 * inline SVG paths, reusing the library's artwork without loading Compose or a
 * map engine.
 */
export function vectorPaths(vector: string, tint?: string): string {
  const attributes: Record<string, string> = {
    pathData: "d",
    fillColor: "fill",
    fillAlpha: "fill-opacity",
    fillType: "fill-rule",
    strokeColor: "stroke",
    strokeAlpha: "stroke-opacity",
    strokeWidth: "stroke-width",
    strokeLineCap: "stroke-linecap",
    strokeLineJoin: "stroke-linejoin",
  };
  return [...vector.matchAll(/<path\b[\s\S]*?\/>/g)]
    .map(([path]) =>
      path.replace(/android:(\w+)="([^"]*)"/g, (_, name, value) => {
        if (name === "fillColor" && tint) value = tint;
        if (name === "fillType")
          value = value === "evenOdd" ? "evenodd" : "nonzero";
        return `${attributes[name]}="${value}"`;
      }),
    )
    .join("\n");
}
