use mln_plugin::PluginRegistrar;

mod atmosphere;
mod globe;
mod surface;

mln_plugin_c::export_plugin!(|registrar| {
    registrar.add_layer_plugin(surface::IridescentSurfacePlugin::default())?;
    registrar.add_layer_plugin(atmosphere::GlobeAtmospherePlugin::default())?;
    Ok(())
});
