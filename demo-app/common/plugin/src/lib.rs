use mln_plugin::PluginRegistrar;

mod effects;

mln_plugin_c::export_plugin!(|registrar| {
    registrar.add_layer_plugin(effects::Plugin::default())
});
