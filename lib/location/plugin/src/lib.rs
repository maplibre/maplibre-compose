use mln_location_puck::LocationPuckPlugin;
use mln_plugin::Result;
use mln_plugin_c::PluginRegistrar;

fn register_location_puck(registrar: &mut PluginRegistrar<'_>) -> Result<()> {
    registrar.register_layer(LocationPuckPlugin::new())?;
    Ok(())
}

mln_plugin_c::export_plugin!(mln_location_puck_entry, register_location_puck);
