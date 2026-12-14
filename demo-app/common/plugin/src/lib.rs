use mln_ngon::NgonPlugin;
use mln_plugin::Result;
use mln_plugin_c::PluginRegistrar;

fn register(registrar: &mut PluginRegistrar<'_>) -> Result<()> {
    registrar.register_layer(NgonPlugin::new())?;
    Ok(())
}

mln_plugin_c::export_plugin!(register);
