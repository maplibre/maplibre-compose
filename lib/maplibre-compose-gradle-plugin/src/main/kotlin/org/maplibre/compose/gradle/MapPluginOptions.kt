package org.maplibre.compose.gradle

import org.gradle.api.Action
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.SetProperty
import org.gradle.api.tasks.Nested

/**
 * How the build compiles a MapLibre plugin and packages it into this module. Set these in
 * [MaplibreComposeExtension.mapPlugin].
 *
 * Configure a build system such as [cargo], set [packageName], and optionally enable
 * [generateLayers]. The build compiles the plugin for each target the module declares, adds the
 * binaries to the module, and generates a `MapPlugin` property that loads them.
 */
@MaplibreComposeDsl
public abstract class MapPluginOptions internal constructor() {
  /** The Kotlin package of the generated declarations. Required. */
  public abstract val packageName: Property<String>

  /**
   * The name of the generated `MapPlugin` property. Defaults to [libraryName] in PascalCase, ending
   * in `Plugin`: `example_layers` becomes `ExampleLayersPlugin`.
   */
  public abstract val propertyName: Property<String>

  /**
   * The plugin's library name, which names the compiled files. With [cargo], defaults to the `name`
   * of the `[lib]` table in `Cargo.toml`, or else the package name with `-` replaced by `_`.
   */
  public abstract val libraryName: Property<String>

  /**
   * The symbol of the entry function that the plugin exports. Defaults to `mln_plugin_entry`, the
   * name `export_plugin!` uses when it is given no symbol. Apple targets link plugins statically,
   * so two plugins in one application need different symbols there.
   */
  public abstract val entrySymbol: Property<String>

  /**
   * Whether the generated `MapPlugin` property is `public` instead of `internal`. Defaults to
   * `false`. [LayerGenerationOptions.publicApi] inherits this value by default.
   */
  public abstract val publicApi: Property<Boolean>

  /**
   * Fully qualified opt-in annotation names, such as
   * `org.maplibre.compose.ExperimentalMaplibreComposeApi`, applied to the generated `MapPlugin`
   * property. Empty by default. [LayerGenerationOptions.optInAnnotations] inherits this set by
   * default.
   */
  public abstract val optInAnnotations: SetProperty<String>

  /** Options for Android targets. */
  @get:Nested public abstract val android: AndroidOptions

  /** Configures [android]. */
  public fun android(action: Action<in AndroidOptions>) {
    action.execute(android)
  }

  /** Options for the desktop JVM target. */
  @get:Nested public abstract val desktop: DesktopBuildOptions

  /** Configures [desktop]. */
  public fun desktop(action: Action<in DesktopBuildOptions>) {
    action.execute(desktop)
  }

  /** Creates and wires [CargoOptions] on the first [cargo] call. */
  internal var enableCargo: (() -> CargoOptions)? = null

  /** Configured Cargo options, or null if [cargo] has not been called. */
  internal var cargoOptions: CargoOptions? = null
    private set

  /** Name of the selected build system, used to reject configuring multiple build systems. */
  internal var selectedBuildSystem: String? = null
    private set

  /** Backing options for [generateLayers]; initialized by [MaplibreComposeGradlePlugin]. */
  internal lateinit var layerOptions: LayerGenerationOptions

  /**
   * Builds the plugin with Cargo using default [CargoOptions].
   *
   * Only one build system can be configured in a `mapPlugin { }` block; repeated [cargo] calls
   * configure the same options.
   */
  public fun cargo() {
    ensureCargo()
  }

  /**
   * Builds the plugin with Cargo and configures [CargoOptions].
   *
   * Only one build system can be configured in a `mapPlugin { }` block; repeated [cargo] calls
   * configure the same options.
   */
  public fun cargo(action: Action<in CargoOptions>) {
    action.execute(ensureCargo())
  }

  private fun ensureCargo(): CargoOptions {
    selectBuildSystem("cargo")
    return cargoOptions ?: checkNotNull(enableCargo) { NotConfigured }().also { cargoOptions = it }
  }

  private fun selectBuildSystem(name: String) {
    val existing = selectedBuildSystem
    if (existing != null && existing != name) {
      throw GradleException(
        "mapPlugin { } can only configure one build system, but both $existing { } and " +
          "$name { } were configured.",
      )
    }
    selectedBuildSystem = name
  }

  /**
   * Enables generating a composable and builder for each layer type the plugin registers, using
   * default [LayerGenerationOptions].
   */
  public fun generateLayers() {
    layerOptions.enabled.convention(true)
  }

  /**
   * Enables generating a composable and builder for each layer type the plugin registers, and
   * configures [LayerGenerationOptions].
   */
  public fun generateLayers(action: Action<in LayerGenerationOptions>) {
    layerOptions.enabled.convention(true)
    action.execute(layerOptions)
  }

  override fun toString(): String {
    val pkg = packageName.orNull ?: "<unset>"
    val build = selectedBuildSystem ?: "none"
    val layers =
      if (::layerOptions.isInitialized && layerOptions.enabled.getOrElse(false)) "on" else "off"
    return "MapPluginOptions(packageName=$pkg, build=$build, layers=$layers)"
  }

  /** Cargo build options for a MapLibre plugin crate. */
  @MaplibreComposeDsl
  public abstract class CargoOptions internal constructor() {
    /** The directory that holds the crate's `Cargo.toml`. Defaults to `plugin` in the module. */
    public abstract val crateDirectory: DirectoryProperty

    /**
     * Whether Cargo runs with `--locked`, which fails the build if `Cargo.lock` is missing or out
     * of date instead of rewriting it. Defaults to `true`.
     */
    public abstract val locked: Property<Boolean>

    /**
     * Whether Cargo rebuilds Rust's standard library with `-Zbuild-std=std,panic_abort` and
     * `-Zbuild-std-features=optimize_for_size`.
     *
     * Rebuilding `std` shrinks plugin binaries by roughly 35–50%, but requires a nightly Rust
     * toolchain with the `rust-src` component. Set to `false` to build with a stable Rust
     * toolchain. Defaults to `true`.
     */
    public abstract val buildStd: Property<Boolean>

    /**
     * The Cargo build profile (`--profile`), such as `"release"` or `"dev-opt"`. Defaults to
     * `"release"`.
     */
    public abstract val profile: Property<String>

    /** Cargo feature names passed via `--features`. Empty by default. */
    public abstract val features: SetProperty<String>

    /** Whether Cargo runs with `--no-default-features`. Defaults to `false`. */
    public abstract val noDefaultFeatures: Property<Boolean>

    /**
     * Whether the build fails when `Cargo.lock` takes `mln-rs` from a different Git revision than
     * the one this version of MapLibre Compose runs. A plugin built against another revision can
     * fail to load. Defaults to `true`.
     */
    public abstract val checkMlnRsRevision: Property<Boolean>

    /** Environment variables added to each Cargo invocation. */
    public abstract val environment: MapProperty<String, String>
  }

  /**
   * How a composable is generated for each layer type the plugin registers.
   *
   * For a layer type such as `com.example.heat`, the build generates a composable `HeatLayer` and
   * its builder `HeatLayerBuilder`, which has one property for each style property the layer type
   * declares. To read the declarations, the build compiles the plugin as a shared library for the
   * build machine and invokes its [entrySymbol].
   */
  @MaplibreComposeDsl
  public abstract class LayerGenerationOptions internal constructor() {
    /**
     * Whether to generate layer composables. Defaults to `true` once [generateLayers] is called;
     * set to `false` to disable generation conditionally.
     */
    public abstract val enabled: Property<Boolean>

    /**
     * The Kotlin package of the generated layer composables. Defaults to
     * [MapPluginOptions.packageName].
     */
    public abstract val packageName: Property<String>

    /**
     * Whether the generated composables, builders, and enum types are `public` instead of
     * `internal`. Defaults to [MapPluginOptions.publicApi].
     */
    public abstract val publicApi: Property<Boolean>

    /**
     * Fully qualified opt-in annotation names, such as
     * `org.maplibre.compose.ExperimentalMaplibreComposeApi`, applied to each generated composable,
     * builder, and enum type. Defaults to [MapPluginOptions.optInAnnotations].
     */
    public abstract val optInAnnotations: SetProperty<String>

    /**
     * Style names of the number and vector properties that are measured in logical pixels, such as
     * `heat-radius`. Their builder properties take `Dp` and `DpOffset` values; the others take
     * `Float` and `Offset`.
     */
    public abstract val dpProperties: SetProperty<String>
  }

  /** How the plugin is built for Android. */
  @MaplibreComposeDsl
  public abstract class AndroidOptions internal constructor() {
    /**
     * The ABIs to build. Defaults to [AndroidAbi.All], the ABIs that MapLibre Compose's Android
     * runtime ships. Each ABI needs its target toolchain installed.
     */
    public abstract val abis: SetProperty<AndroidAbi>

    /**
     * The NDK version whose linker links the plugin, such as `29.0.14206865`. It must be installed
     * in the Android SDK, or be the NDK that `ANDROID_NDK_HOME` names. When unset, the build uses
     * `ANDROID_NDK_HOME`, or else the newest NDK installed in the SDK.
     */
    public abstract val ndkVersion: Property<String>
  }

  /** How the plugin is built for the desktop JVM. */
  @MaplibreComposeDsl
  public abstract class DesktopBuildOptions internal constructor() {
    /**
     * The platforms to package. Defaults to the platform the build runs on
     * ([DesktopTarget.current]). Cross-compiling any other platform requires a linker for it; see
     * [prebuiltDirectory] for packaging libraries built elsewhere.
     */
    public abstract val targets: SetProperty<DesktopTarget>

    /**
     * A directory of libraries built on other machines, each at `<platform>/<file>`, such as
     * `linux-x64/libexample.so`. When set, the build packages every platform of [targets] from here
     * and compiles none.
     */
    public abstract val prebuiltDirectory: DirectoryProperty
  }

  private companion object {
    const val NotConfigured = "mapPlugin { } is not configured by the org.maplibre.compose plugin."
  }
}
