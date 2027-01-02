//! Compiles the plugin's GLSL to the Vulkan modules that it ships. Vulkan loads only these, so run
//! `mise run generate:demo-shaders` after a change to the GLSL, a program's layout, or the mln-rs
//! revision.

use std::error::Error;
use std::path::{Path, PathBuf};

use demo_map::{atmosphere::GlobeAtmospherePlugin, surface::IridescentSurfacePlugin};
use mln_plugin::{Host, LayerPlugin, Program, ProgramDesc, backend::HostBackend};

fn main() -> Result<(), Box<dyn Error>> {
    compile(GlobeAtmospherePlugin::default(), "atmosphere/atmosphere.br")?;
    compile(IridescentSurfacePlugin::default(), "surface/surface.br")?;
    Ok(())
}

/// Initializes `plugin` with a host that compiles its one program into `output`, so the modules
/// match the layout that the plugin declares.
fn compile(mut plugin: impl LayerPlugin, output: &str) -> mln_plugin::Result<()> {
    let sources = Path::new(env!("CARGO_MANIFEST_DIR")).join("../src");
    plugin.init(&Host::from_backend(&Compiler {
        output: sources.join(output),
    }))
}

struct Compiler {
    output: PathBuf,
}

impl HostBackend for Compiler {
    fn create_program(&self, desc: &ProgramDesc<'_>) -> mln_plugin::Result<Program> {
        let desc = ProgramDesc {
            spirv: None,
            ..*desc
        };
        let glsl = desc
            .glsl_es
            .ok_or_else(|| mln_plugin::Error::invalid_argument("missing GLSL"))?;
        let pack = mln_glsl::compiler::compile_plugin(&desc, glsl.vertex, glsl.fragment, &[&[]])
            .map_err(mln_plugin::Error::native)?;
        std::fs::write(&self.output, pack)
            .map_err(|error| mln_plugin::Error::native(error.to_string()))?;
        mln_engine::plugin::create_program(&desc)
    }
}
