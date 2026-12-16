mln_plugin_c::export_plugin!(|registrar| {
    mln_gltf::register(registrar)?;
    mln_clip::register(registrar)?;
    Ok(())
});
