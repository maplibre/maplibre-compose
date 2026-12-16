use mln_plugin::Result;
use mln_plugin_c::PluginRegistrar;

fn register_extra_plugins(registrar: &mut PluginRegistrar<'_>) -> Result<()> {
    mln_camera_scale::register(registrar)?;
    mln_color_expressions::register(registrar)?;
    mln_projections::register(registrar)?;
    mln_ngon::register(registrar)?;
    mln_debug_overlays::register(registrar)?;
    mln_particles::register(registrar)?;
    mln_gltf::register(registrar)?;
    mln_image_process::register(registrar)?;
    mln_space::register(registrar)?;
    mln_clip::register(registrar)?;
    Ok(())
}

mln_plugin_c::export_plugin!(mln_extra_plugins_entry, register_extra_plugins);
