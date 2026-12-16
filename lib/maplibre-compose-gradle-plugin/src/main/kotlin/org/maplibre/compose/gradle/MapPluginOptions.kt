package org.maplibre.compose.gradle

import org.gradle.api.Action
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.SetProperty
import org.gradle.api.tasks.Nested

/**
 * How the build compiles a MapLibre plugin crate and packages it into this module. Set these in
 * [MaplibreComposeExtension.mapPlugin].
 *
 * The crate is a Rust library that exports a plugin entry function with `mln_plugin_c`'s
 * `export_plugin!` macro. The build compiles it for each target the module declares, adds the
 * binaries to the module, and generates an `internal val` of type
 * `org.maplibre.compose.map.MapPlugin` that loads them.
 */
public abstract class MapPluginOptions internal constructor() {
  /** The directory that holds the crate's `Cargo.toml`. Defaults to `plugin` in the module. */
  public abstract val crateDirectory: DirectoryProperty

  /** The Kotlin package of the generated declarations. Required. */
  public abstract val packageName: Property<String>

  /**
   * The name of the generated `MapPlugin` property. Defaults to [libraryName] in PascalCase, ending
   * in `Plugin`: `example_layers` becomes `ExampleLayersPlugin`.
   */
  public abstract val propertyName: Property<String>

  /**
   * The crate's library name, which names the compiled files. Defaults to the `name` of the `[lib]`
   * table in `Cargo.toml`, or else the package name with `-` replaced by `_`.
   */
  public abstract val libraryName: Property<String>

  /**
   * The symbol of the entry function that the crate exports. Defaults to `mln_plugin_entry`, the
   * name `export_plugin!` uses when it is given no symbol. Apple targets link plugins statically,
   * so two plugin crates in one application need different symbols there.
   */
  public abstract val entrySymbol: Property<String>

  /**
   * Whether Cargo runs with `--locked`, which fails the build if `Cargo.lock` is missing or out of
   * date instead of rewriting it. Defaults to true.
   */
  public abstract val locked: Property<Boolean>

  /**
   * Whether the build fails when `Cargo.lock` takes mln-rs from a different Git revision than the
   * one this version of MapLibre Compose runs. A plugin built against another revision can fail to
   * load. Defaults to true.
   */
  public abstract val checkMlnRsRevision: Property<Boolean>

  /** Environment variables added to each Cargo invocation. */
  public abstract val cargoEnvironment: MapProperty<String, String>

  /** Options for Android targets. */
  @get:Nested public abstract val android: AndroidOptions

  /** Configures [android]. */
  public fun android(action: Action<in AndroidOptions>) {
    action.execute(android)
  }

  /** Options for the desktop JVM target. */
  @get:Nested public abstract val desktop: DesktopOptions

  /** Configures [desktop]. */
  public fun desktop(action: Action<in DesktopOptions>) {
    action.execute(desktop)
  }

  /** Options for the composables generated for the crate's layer types. */
  @get:Nested public abstract val layers: LayerOptions

  /**
   * Configures [layers] and turns composable generation on unless [LayerOptions.generate] is set to
   * false.
   */
  public fun layers(action: Action<in LayerOptions>) {
    layers.generate.convention(true)
    action.execute(layers)
  }

  /**
   * How a composable is generated for each layer type the crate registers.
   *
   * For a layer type such as `com.example.heat`, the build generates an `internal` composable
   * `HeatLayer` and its builder `HeatLayerBuilder`, which has one property for each style property
   * the layer type declares. To read the declarations, the build compiles the crate as a shared
   * library for the build machine and invokes its [entrySymbol].
   */
  public abstract class LayerOptions internal constructor() {
    /**
     * Whether to generate the composables. Defaults to false, or true when configured through
     * [MapPluginOptions.layers].
     */
    public abstract val generate: Property<Boolean>

    /**
     * The Kotlin package of the generated layer composables. Defaults to
     * [MapPluginOptions.packageName].
     */
    public abstract val packageName: Property<String>

    /**
     * Whether the generated composables, builders, and enum types are `public` instead of
     * `internal`. Defaults to false.
     */
    public abstract val publicApi: Property<Boolean>

    /**
     * Fully qualified opt-in annotation names, such as
     * `org.maplibre.compose.ExperimentalMaplibreComposeApi`, applied to each generated composable,
     * builder, and enum type. Empty by default.
     */
    public abstract val optInAnnotations: ListProperty<String>

    /**
     * Style names of the number and vector properties that are measured in logical pixels, such as
     * `heat-radius`. Their builder properties take `Dp` and `DpOffset` values; the others take
     * `Float` and `Offset`.
     */
    public abstract val dpProperties: SetProperty<String>
  }

  /** How the plugin is built for Android. */
  public abstract class AndroidOptions internal constructor() {
    /**
     * The ABIs to build. Defaults to `arm64-v8a`, `armeabi-v7a`, `x86_64`, and `x86`, the ABIs that
     * MapLibre Compose's Android runtime ships. Each ABI needs its Rust target installed.
     */
    public abstract val abis: ListProperty<String>

    /**
     * The NDK version whose linker links the plugin, such as `29.0.14206865`. It must be installed
     * in the Android SDK, or be the NDK that `ANDROID_NDK_HOME` names. When unset, the build uses
     * `ANDROID_NDK_HOME`, or else the newest NDK installed in the SDK.
     */
    public abstract val ndkVersion: Property<String>
  }

  /** How the plugin is built for the desktop JVM. */
  public abstract class DesktopOptions internal constructor() {
    /**
     * The platforms to package, from `macos-arm64`, `linux-x64`, `linux-arm64`, `windows-x64`, and
     * `windows-arm64`. Defaults to the platform the build runs on. Cargo cross-compiles any other
     * platform, which needs a linker for it; see [prebuiltDirectory] for packaging libraries built
     * elsewhere.
     */
    public abstract val targets: ListProperty<String>

    /**
     * A directory of libraries built on other machines, each at `<platform>/<file>`, such as
     * `linux-x64/libexample.so`. When set, the build packages every platform of [targets] from here
     * and compiles none.
     */
    public abstract val prebuiltDirectory: DirectoryProperty
  }
}
