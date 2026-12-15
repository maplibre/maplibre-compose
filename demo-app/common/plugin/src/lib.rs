use mln_ngon::NgonPlugin;

mln_plugin_c::export_plugin!(|registrar| {
    registrar.register_layer(NgonPlugin::new())?;
    Ok(())
});
