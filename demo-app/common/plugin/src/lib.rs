use mln_ngon::NgonPlugin;
use mln_plugin::{PluginRegistrar, Result};

/// Registers the demo's plugins. Generic over the registrar so that the map-plugin Gradle plugin
/// can also call it at build time to read the layers' properties.
pub fn register<R: PluginRegistrar>(registrar: &mut R) -> Result<()> {
    registrar.add_layer_plugin(NgonPlugin::new())
}

mln_plugin_c::export_plugin!(|registrar| register(registrar));
