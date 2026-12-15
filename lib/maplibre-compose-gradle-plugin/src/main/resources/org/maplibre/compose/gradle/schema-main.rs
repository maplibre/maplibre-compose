// Prints, as JSON, the layer types that a map plugin crate registers and their properties.
//
// The org.maplibre.compose Gradle plugin builds this program for the build machine, with the plugin crate
// as the `plugin` dependency, and generates a Kotlin composable for each layer it prints.

use mln_plugin::{
    ExpressionPlugin, LayerInput, LayerPlugin, PluginRegistrar, ProjectionPlugin, PropertyDefault, PropertyScope,
    Result, StyleMember, TargetRouter,
};

#[derive(Default)]
struct Recorder {
    layers: Vec<String>,
}

fn string(value: &str) -> String {
    let mut out = String::from("\"");
    for c in value.chars() {
        match c {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            c if (c as u32) < 0x20 => out.push_str(&format!("\\u{:04x}", c as u32)),
            c => out.push(c),
        }
    }
    out.push('"');
    out
}

fn default(value: &PropertyDefault<'_>) -> String {
    match value {
        PropertyDefault::Float(v) => format!("\"type\":\"float\",\"value\":{v}"),
        PropertyDefault::Bool(v) => format!("\"type\":\"bool\",\"value\":{v}"),
        PropertyDefault::Color(c) => format!("\"type\":\"color\",\"value\":[{},{},{},{}]", c.r, c.g, c.b, c.a),
        PropertyDefault::Vec2(v) => {
            let [x, y]: [f32; 2] = (*v).into();
            format!("\"type\":\"vec2\",\"value\":[{x},{y}]")
        }
        PropertyDefault::LatLng(v) => format!("\"type\":\"lat-lng\",\"value\":[{},{}]", v.latitude, v.longitude),
        PropertyDefault::RotationDegrees(v) => format!("\"type\":\"rotation\",\"value\":{v}"),
        PropertyDefault::String(v) => format!("\"type\":\"string\",\"value\":{}", string(v)),
        PropertyDefault::Enum { variants, default_index } => format!(
            "\"type\":\"enum\",\"variants\":[{}],\"value\":{}",
            variants.iter().map(|v| string(v)).collect::<Vec<_>>().join(","),
            string(variants.get(*default_index as usize).copied().unwrap_or(""))
        ),
        PropertyDefault::Resource { default_url, .. } => {
            format!("\"type\":\"resource\",\"value\":{}", string(default_url))
        }
    }
}

impl PluginRegistrar for Recorder {
    fn add_layer_plugin<P: LayerPlugin>(&mut self, plugin: P) -> Result<()> {
        let desc = plugin.desc();
        let input = match desc.input {
            LayerInput::Frame => "frame",
            LayerInput::ViewportTiles => "viewport-tiles",
            LayerInput::GeometryTiles => "geometry-tiles",
            LayerInput::RasterTiles => "raster-tiles",
            LayerInput::RasterDemTiles => "raster-dem-tiles",
            LayerInput::SourceTiles => "source-tiles",
        };
        let properties = desc
            .properties
            .iter()
            .map(|property| {
                format!(
                    "{{\"name\":{},\"scope\":\"{}\",\"dataDriven\":{},\"transitions\":{},{}}}",
                    string(property.name),
                    match property.scope {
                        PropertyScope::Paint => "paint",
                        PropertyScope::Layout => "layout",
                    },
                    property.data_driven,
                    property.transitions,
                    default(&property.default)
                )
            })
            .collect::<Vec<_>>()
            .join(",");
        self.layers
            .push(format!("{{\"type\":{},\"input\":\"{input}\",\"properties\":[{properties}]}}", string(desc.name)));
        Ok(())
    }

    fn add_expression_plugin<P: ExpressionPlugin>(&mut self, _plugin: P) -> Result<()> {
        Ok(())
    }

    fn add_projection_plugin<P: ProjectionPlugin>(&mut self, _plugin: P) -> Result<()> {
        Ok(())
    }

    fn add_member_plugin<M: StyleMember>(&mut self, _member: M) -> Result<()> {
        Ok(())
    }

    fn add_router_plugin<R: TargetRouter>(&mut self, _router: R) -> Result<()> {
        Ok(())
    }
}

fn main() {
    let mut recorder = Recorder::default();
    if let Err(error) = plugin::REGISTER_FUNCTION(&mut recorder) {
        eprintln!("The plugin crate's REGISTER_FUNCTION function failed: {error:?}");
        std::process::exit(1);
    }
    println!("{{\"layers\":[{}]}}", recorder.layers.join(","));
}
