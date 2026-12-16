//! Thin-film iridescent shading across the 3D globe surface.

use core::mem::offset_of;
use std::sync::{Arc, OnceLock};

use bytemuck::{Pod, Zeroable};
use mln_plugin::{
    BlockDesc, BlockMember, BlockMemberType, Draws, Error, EvaluateCx, EvaluatedLayer, Evaluation,
    Host, LayerDesc, LayerInput, LayerInstance, LayerPlugin, PrepareCx, Program,
    PropertyDefault as Value, PropertyDesc as Property, RenderPasses, Result,
};

use crate::globe::{self, Clock, GlobeRays, Quad, Shaders};

#[repr(u32)]
enum Slot {
    Time,
    Speed,
    Scale,
    Sheen,
}

const PROPERTIES: &[Property<'static>] = &[
    Property::paint("iridescent-time", Value::Float(-1.0)).with_transitions(false),
    Property::paint("iridescent-speed", Value::Float(1.0)),
    Property::paint("iridescent-scale", Value::Float(1.0)),
    Property::paint("iridescent-sheen", Value::Float(1.0)),
];

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
struct SurfaceUniforms {
    rays: [f32; 16],
    eye: [f32; 4],
    light: [f32; 4],
    /// `[time, transition, scale, sheen]`.
    params: [f32; 4],
}

pub struct IridescentSurfacePlugin {
    program: Option<Program>,
    clock_origin: Arc<OnceLock<i64>>,
}

impl IridescentSurfacePlugin {
    pub fn new(clock_origin: Arc<OnceLock<i64>>) -> Self {
        Self {
            program: None,
            clock_origin,
        }
    }
}

impl LayerPlugin for IridescentSurfacePlugin {
    type Instance = IridescentSurface;

    fn desc(&self) -> LayerDesc<'_> {
        LayerDesc {
            properties: PROPERTIES,
            ..LayerDesc::new("org.maplibre.demo.iridescent-surface", LayerInput::Frame)
        }
    }

    fn init(&mut self, host: &Host<'_>) -> Result<()> {
        let block = BlockDesc {
            name: "IridescentSurfaceUBO",
            byte_size: size_of::<SurfaceUniforms>() as u32,
            members: &[
                BlockMember::new(
                    "rays",
                    BlockMemberType::Mat4,
                    offset_of!(SurfaceUniforms, rays) as u32,
                ),
                BlockMember::new(
                    "eye",
                    BlockMemberType::Vec4,
                    offset_of!(SurfaceUniforms, eye) as u32,
                ),
                BlockMember::new(
                    "light",
                    BlockMemberType::Vec4,
                    offset_of!(SurfaceUniforms, light) as u32,
                ),
                BlockMember::new(
                    "params",
                    BlockMemberType::Vec4,
                    offset_of!(SurfaceUniforms, params) as u32,
                ),
            ],
        };
        let shaders = Shaders {
            glsl_fragment: include_str!("surface.frag.glsl"),
            wgsl_fragment: include_str!("surface.frag.wgsl"),
            msl: include_str!("surface.metal"),
        };
        self.program = Some(globe::create_program(
            host,
            "IridescentSurfaceShader",
            block,
            &["rays", "eye", "light", "params"],
            &shaders,
        )?);
        Ok(())
    }

    fn create_instance(&self, _: EvaluatedLayer<'_>) -> Result<IridescentSurface> {
        Ok(IridescentSurface {
            program: self
                .program
                .clone()
                .ok_or_else(|| Error::invalid_state("uninitialized iridescent surface shader"))?,
            clock_origin: self.clock_origin.clone(),
            clock: Clock::default(),
            quad: Quad::default(),
        })
    }
}

pub struct IridescentSurface {
    program: Program,
    clock_origin: Arc<OnceLock<i64>>,
    clock: Clock,
    quad: Quad,
}

impl LayerInstance for IridescentSurface {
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

impl IridescentSurface {
    fn draw(&mut self, cx: &mut PrepareCx<'_, ()>, draws: &mut Draws<'_>) -> Result<()> {
        let layer = cx.evaluated();
        let Some(globe) = GlobeRays::from_frame(cx.frame())? else {
            return Ok(());
        };
        let uniforms = SurfaceUniforms {
            rays: globe.rays,
            eye: [globe.eye[0], globe.eye[1], globe.eye[2], 0.0],
            light: [globe.light[0], globe.light[1], globe.light[2], 0.0],
            params: [
                self.clock.seconds(),
                globe.transition,
                layer.paint_f32(Slot::Scale as u32)?.clamp(0.25, 3.0),
                layer.paint_f32(Slot::Sheen as u32)?.clamp(0.0, 2.0),
            ],
        };
        let mesh = self.quad.mesh(cx, &self.program)?;
        globe::draw(draws, &self.program, mesh, bytemuck::bytes_of(&uniforms))
    }
}
