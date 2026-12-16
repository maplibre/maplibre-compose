//! Iridescent atmospheric limb glow and subtle surface reflection around the 3D globe.

use core::mem::offset_of;
use std::sync::{Arc, OnceLock};

use bytemuck::{Pod, Zeroable};
use mln_plugin::{
    BlockDesc, BlockMember, BlockMemberType, Color, Draws, Error, EvaluateCx, EvaluatedLayer,
    Evaluation, Host, LayerDesc, LayerInput, LayerInstance, LayerPlugin, PrepareCx, Program,
    PropertyDefault as Value, PropertyDesc as Property, RenderPasses, Result,
};

use crate::globe::{self, Clock, GlobeRays, Quad, Shaders};

#[repr(u32)]
enum Slot {
    Time,
    Speed,
    Thickness,
    Reflection,
    Color,
}

const DEFAULT_COLOR: Color = Color::rgba(0.12, 0.74, 1.0, 1.0);

const PROPERTIES: &[Property<'static>] = &[
    Property::paint("atmosphere-time", Value::Float(-1.0)).with_transitions(false),
    Property::paint("atmosphere-speed", Value::Float(1.0)),
    Property::paint("atmosphere-thickness", Value::Float(1.0)),
    Property::paint("atmosphere-reflection", Value::Float(1.0)),
    Property::paint("atmosphere-color", Value::Color(DEFAULT_COLOR)),
];

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
struct AtmosphereUniforms {
    rays: [f32; 16],
    eye: [f32; 4],
    tint: [f32; 4],
    /// `[time, transition, thickness, reflection]`.
    params: [f32; 4],
}

pub struct GlobeAtmospherePlugin {
    program: Option<Program>,
    clock_origin: Arc<OnceLock<i64>>,
}

impl GlobeAtmospherePlugin {
    pub fn new(clock_origin: Arc<OnceLock<i64>>) -> Self {
        Self {
            program: None,
            clock_origin,
        }
    }
}

impl LayerPlugin for GlobeAtmospherePlugin {
    type Instance = GlobeAtmosphere;

    fn desc(&self) -> LayerDesc<'_> {
        LayerDesc {
            properties: PROPERTIES,
            ..LayerDesc::new("org.maplibre.demo.globe-atmosphere", LayerInput::Frame)
        }
    }

    fn init(&mut self, host: &Host<'_>) -> Result<()> {
        let block = BlockDesc {
            name: "GlobeAtmosphereUBO",
            byte_size: size_of::<AtmosphereUniforms>() as u32,
            members: &[
                BlockMember::new(
                    "rays",
                    BlockMemberType::Mat4,
                    offset_of!(AtmosphereUniforms, rays) as u32,
                ),
                BlockMember::new(
                    "eye",
                    BlockMemberType::Vec4,
                    offset_of!(AtmosphereUniforms, eye) as u32,
                ),
                BlockMember::new(
                    "tint",
                    BlockMemberType::Vec4,
                    offset_of!(AtmosphereUniforms, tint) as u32,
                ),
                BlockMember::new(
                    "params",
                    BlockMemberType::Vec4,
                    offset_of!(AtmosphereUniforms, params) as u32,
                ),
            ],
        };
        let shaders = Shaders {
            glsl_fragment: include_str!("atmosphere.frag.glsl"),
            wgsl_fragment: include_str!("atmosphere.frag.wgsl"),
            msl: include_str!("atmosphere.metal"),
        };
        self.program = Some(globe::create_program(
            host,
            "GlobeAtmosphereShader",
            block,
            &["rays", "eye", "tint", "params"],
            &shaders,
        )?);
        Ok(())
    }

    fn create_instance(&self, _: EvaluatedLayer<'_>) -> Result<GlobeAtmosphere> {
        Ok(GlobeAtmosphere {
            program: self
                .program
                .clone()
                .ok_or_else(|| Error::invalid_state("uninitialized globe atmosphere shader"))?,
            clock_origin: self.clock_origin.clone(),
            clock: Clock::default(),
            quad: Quad::default(),
        })
    }
}

pub struct GlobeAtmosphere {
    program: Program,
    clock_origin: Arc<OnceLock<i64>>,
    clock: Clock,
    quad: Quad,
}

impl LayerInstance for GlobeAtmosphere {
    type TileResources = ();

    fn evaluate(&mut self, cx: EvaluateCx<'_>) -> Evaluation {
        let layer = cx.evaluated();
        let time = layer.paint_f32(Slot::Time as u32).unwrap_or(-1.0);
        let speed = layer
            .paint_f32(Slot::Speed as u32)
            .unwrap_or(0.0)
            .clamp(0.0, 10.0);
        self.clock
            .advance(&self.clock_origin, cx.time_point_ns(), time, speed);
        Evaluation {
            passes: RenderPasses::TRANSLUCENT,
            needs_repaint: speed > 0.0 && time < 0.0 && cx.time_point_ns().is_some(),
            ..Evaluation::default()
        }
    }

    fn prepare(&mut self, cx: &mut PrepareCx<'_, ()>, draws: &mut Draws<'_>) {
        let _ = self.draw(cx, draws);
    }
}

impl GlobeAtmosphere {
    fn draw(&mut self, cx: &mut PrepareCx<'_, ()>, draws: &mut Draws<'_>) -> Result<()> {
        let layer = cx.evaluated();
        let Some(globe) = GlobeRays::from_frame(cx.frame())? else {
            return Ok(());
        };
        let color = layer.paint_color(Slot::Color as u32)?;
        let uniforms = AtmosphereUniforms {
            rays: globe.rays,
            eye: [globe.eye[0], globe.eye[1], globe.eye[2], 0.0],
            tint: [color.r, color.g, color.b, color.a],
            params: [
                self.clock.seconds(),
                globe.transition,
                layer.paint_f32(Slot::Thickness as u32)?.clamp(0.2, 3.0),
                layer.paint_f32(Slot::Reflection as u32)?.clamp(0.0, 2.0),
            ],
        };
        let mesh = self.quad.mesh(cx, &self.program)?;
        globe::draw(draws, &self.program, mesh, bytemuck::bytes_of(&uniforms))
    }
}
