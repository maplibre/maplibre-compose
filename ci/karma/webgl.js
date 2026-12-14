const fs = require("node:fs");
const path = require("node:path");

config.set({
  client: { mocha: { timeout: 60000 } },
});

// Run after Kotlin's Karma adapter and before the Wasm test module registers its tests.
config.files.splice(1, 0, {
  pattern: "kotlin/wasm-adapter.js",
  included: true,
  served: true,
  watched: false,
});

config.customLaunchers.ChromeHeadlessNoSandbox.flags.push(
  "--use-gl=angle",
  "--use-angle=swiftshader",
  "--enable-unsafe-swiftshader",
);

if (fs.existsSync(path.join(config.basePath, "kotlin/composeResources"))) {
  config.proxies["/composeResources/"] = "/base/kotlin/composeResources/";
  config.files.push({
    pattern: "kotlin/composeResources/**/*",
    included: false,
    served: true,
    watched: false,
  });
}

// karma-webpack forces splitChunks (chunks: "all") into commons.js and discards custom
// optimization settings, breaking webpack's bundling of the runtime's tile_worker.js Web Worker.
// Serve @maplibre/native-ffi-runtime directly from Karma so its worker and shaper load from
// relative URLs without going through karma-webpack.
let ffiRuntimeDir = null;
try {
  ffiRuntimeDir = path.dirname(
    require.resolve("@maplibre/native-ffi-runtime/package.json", {
      paths: [config.basePath],
    }),
  );
} catch {
  // Modules without @maplibre/native-ffi-runtime (such as :lib:location) do not need this shim.
}
if (ffiRuntimeDir) {
  config.files.push({
    pattern: `${ffiRuntimeDir}/**/*`,
    included: false,
    served: true,
    watched: false,
  });
  config.mime = Object.assign({}, config.mime, {
    "application/wasm": ["wasm"],
  });
  const shimPath = path.join(config.basePath, "kotlin/karma-ffi-runtime.mjs");
  // Karma serves a file outside basePath at "/absolute" + its path, which on
  // Windows gives "/absoluteC:/...", and strips the prefix to find it again.
  const normalizedDir = ffiRuntimeDir.replaceAll("\\", "/");
  const indexUrl = `/absolute${normalizedDir}/index.js`;
  const runtimePath = path
    .join(ffiRuntimeDir, "runtime.mjs")
    .replaceAll("\\", "/");
  fs.writeFileSync(
    shimPath,
    `import { instantiateFrom } from ${JSON.stringify(runtimePath)};\n` +
      `export default async function instantiate(options) {\n` +
      `  const bindings = await import(/* webpackIgnore: true */ ${JSON.stringify(indexUrl)});\n` +
      `  return instantiateFrom(bindings, options);\n` +
      `}\n`,
  );
  config.webpack = {
    ...config.webpack,
    resolve: {
      ...config.webpack?.resolve,
      alias: {
        ...config.webpack?.resolve?.alias,
        "@maplibre/native-ffi-runtime$": shimPath,
      },
    },
  };
}
