use std::sync::{Arc, OnceLock};

use mln_plugin::PluginRegistrar;

mod atmosphere;
mod globe;
mod surface;

mln_plugin_c::export_plugin!(|registrar| {
    let clock_origin = Arc::new(OnceLock::new());
    registrar.add_layer_plugin(surface::IridescentSurfacePlugin::new(clock_origin.clone()))?;
    registrar.add_layer_plugin(atmosphere::GlobeAtmospherePlugin::new(clock_origin))?;
    Ok(())
});
