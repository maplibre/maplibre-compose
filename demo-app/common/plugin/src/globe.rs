//! Shared unit-sphere ray-casting camera math, animation clock, and fullscreen quad helper.

use std::f64::consts::TAU;
use std::sync::OnceLock;

use mln_plugin::{
    AttributeDesc, AttributeFormat, BlockDesc, BufferDesc, BufferKind, ColorMode, CullFaceMode,
    DepthMode, DrawMode, DrawOptions, DrawRange, Draws, Error, Frame, GlslEsMemberPrecision,
    GlslEsSource, GlslPrecision, GlslSource, Host, Mesh, MeshDesc, MslSource, PrepareCx, Program,
    ProgramDesc, ProjectionUniforms, ProjectionVariant, Result, ShaderStages, TileId,
    TileTransform, Variants, VertexAttribute, VertexBinding, WgslSource,
};

/// Shared period across both shaders (`0.38 * 100*TAU = 38*TAU`, `1.7 * 100*TAU = 170*TAU`).
const CLOCK_PERIOD_SECS: f64 = 100.0 * TAU;

/// Integrates live frame timestamps with `speed` without jumping on speed changes, or returns a
/// pinned timestamp when `time >= 0.0` (e.g. for deterministic snapshots).
#[derive(Default)]
pub(crate) struct Clock {
    last: Option<(i64, f32)>,
    seconds: f64,
}

impl Clock {
    pub(crate) fn advance(
        &mut self,
        origin: &OnceLock<i64>,
        now: Option<i64>,
        time: f32,
        speed: f32,
    ) {
        if time >= 0.0 || now.is_none() {
            self.last = None;
            self.seconds = f64::from(time.max(0.0));
        } else if let Some(now) = now {
            let (last, rate) = self.last.replace((now, speed)).unwrap_or_else(|| {
                self.seconds = 0.0;
                (*origin.get_or_init(|| now), speed)
            });
            self.seconds += now.saturating_sub(last) as f64 * 1e-9 * f64::from(rate);
        }
        self.seconds = self.seconds.rem_euclid(CLOCK_PERIOD_SECS);
    }

    pub(crate) fn seconds(&self) -> f32 {
        self.seconds as f32
    }
}

/// Camera rays and eye position in unit-sphere space (where Earth is the unit sphere at the origin).
#[derive(Clone, Copy, Debug)]
pub(crate) struct GlobeRays {
    /// Maps clip-space `(ndc.x, ndc.y, 1, 0)` to an unnormalized world-space ray direction.
    pub rays: [f32; 16],
    /// Camera eye position in unit-sphere coordinates.
    pub eye: [f32; 3],
    /// View-relative upper-left key light direction in unit-sphere coordinates.
    pub light: [f32; 3],
    /// Globe-to-Mercator blend factor (`1.0` = globe, `0.0` = flat Mercator).
    pub transition: f32,
}

impl GlobeRays {
    /// Extracts exact unit-sphere rays for the current frame, or `None` when not in globe mode.
    pub(crate) fn from_frame(frame: Frame<'_>) -> Result<Option<Self>> {
        if !frame.view().info().is_globe {
            return Ok(None);
        }
        let proj =
            frame.tile_projection(TileId::from_canonical(0, 0, 0), TileTransform::default())?;
        if proj.projection_transition <= 0.0 {
            return Ok(None);
        }
        Ok(Self::from_projection(
            &proj.matrix,
            [proj.anchor[0], proj.anchor[1], proj.anchor[2]],
            proj.projection_transition,
        ))
    }

    /// Inverts rows 0, 1, and 3 of column-major anchor-relative globe projection matrix `m`.
    ///
    /// `ProjectionUbo.matrix` maps unit-sphere offsets `P - anchor` into clip space. Ignoring
    /// row 2 drops backend-specific clip-Z ranges while staying exact across any pitch, bearing,
    /// roll, FOV, and viewport padding.
    pub(crate) fn from_projection(
        m: &[f32; 16],
        anchor: [f32; 3],
        transition: f32,
    ) -> Option<Self> {
        let r0 = [m[0] as f64, m[4] as f64, m[8] as f64];
        let r1 = [m[1] as f64, m[5] as f64, m[9] as f64];
        let r3 = [m[3] as f64, m[7] as f64, m[11] as f64];
        let t = [m[12] as f64, m[13] as f64, m[15] as f64];

        let c0 = cross(r1, r3);
        let c1 = cross(r3, r0);
        let c2 = cross(r0, r1);
        let det = dot(r0, c0);
        if det.abs() < 1e-12 || !det.is_finite() {
            return None;
        }
        let inv = 1.0 / det;
        let col0 = scale(c0, inv);
        let col1 = scale(c1, inv);
        let col2 = scale(c2, inv);

        // `A * (eye - anchor) + t = 0`, so `eye = anchor - A^-1 * t`.
        let eye = [
            anchor[0] as f64 - (t[0] * col0[0] + t[1] * col1[0] + t[2] * col2[0]),
            anchor[1] as f64 - (t[0] * col0[1] + t[1] * col1[1] + t[2] * col2[1]),
            anchor[2] as f64 - (t[0] * col0[2] + t[1] * col1[2] + t[2] * col2[2]),
        ];
        if !eye.iter().all(|v| v.is_finite()) {
            return None;
        }

        // Fixed upper-left key light in camera space, transformed into unit-sphere coordinates.
        let right = normalize(col0);
        let up = normalize(col1);
        let toward_camera = normalize(eye);
        let light = normalize([
            toward_camera[0] * 0.80 - right[0] * 0.36 + up[0] * 0.48,
            toward_camera[1] * 0.80 - right[1] * 0.36 + up[1] * 0.48,
            toward_camera[2] * 0.80 - right[2] * 0.36 + up[2] * 0.48,
        ]);

        let rays = [
            col0[0] as f32,
            col0[1] as f32,
            col0[2] as f32,
            0.0,
            col1[0] as f32,
            col1[1] as f32,
            col1[2] as f32,
            0.0,
            col2[0] as f32,
            col2[1] as f32,
            col2[2] as f32,
            0.0,
            0.0,
            0.0,
            0.0,
            1.0,
        ];
        Some(Self {
            rays,
            eye: [eye[0] as f32, eye[1] as f32, eye[2] as f32],
            light: [light[0] as f32, light[1] as f32, light[2] as f32],
            transition,
        })
    }
}

pub(crate) struct Shaders<'a> {
    pub glsl_fragment: &'a str,
    pub wgsl_fragment: &'a str,
    pub msl: &'a str,
}

pub(crate) fn create_program(
    host: &Host<'_>,
    name: &str,
    block: BlockDesc<'_>,
    highp_members: &[&str],
    shaders: &Shaders<'_>,
) -> Result<Program> {
    let glsl_vertex = include_str!("quad.vert.glsl");
    let wgsl_vertex = include_str!("quad.vert.wgsl");
    host.create_program(&ProgramDesc {
        name,
        buffers: &[BufferDesc {
            name: "props",
            kind: BufferKind::Uniform,
            slot: 0,
            stages: ShaderStages::Both,
            variants: Variants::All,
            block: Some(block),
            storage_stride: 0,
        }],
        paint_params: None,
        projection: ProjectionUniforms::None,
        attributes: &[AttributeDesc::new("corner", AttributeFormat::Short2)],
        instance_attributes: &[],
        textures: &[],
        properties: &[],
        wgsl: Some(WgslSource {
            vertex: wgsl_vertex,
            fragment: shaders.wgsl_fragment,
            prelude: "",
        }),
        msl: Some(MslSource {
            vertex_main_function: "vertexMain",
            fragment_main_function: "fragmentMain",
            source: shaders.msl,
            fast_math: true,
        }),
        glsl: Some(GlslSource {
            vertex: glsl_vertex,
            fragment: shaders.glsl_fragment,
        }),
        glsl_es: Some(GlslEsSource {
            vertex: glsl_vertex,
            fragment: shaders.glsl_fragment,
            member_precisions: &[GlslEsMemberPrecision {
                block_name: block.name,
                precision: GlslPrecision::High,
                member_names: highp_members,
            }],
            attribute_precisions: &[],
            highp_samplers: &[],
        }),
    })
}

/// Reusable fullscreen clip-space quad mesh, recreated only when the projection variant changes.
#[derive(Default)]
pub(crate) struct Quad(Option<(ProjectionVariant, Mesh)>);

impl Quad {
    pub(crate) fn mesh(&mut self, cx: &mut PrepareCx<'_, ()>, program: &Program) -> Result<&Mesh> {
        let variant = cx.projection_variant();
        if !matches!(self.0, Some((v, _)) if v == variant) {
            let mut res = cx.resources();
            let corners: [[i16; 2]; 4] = [[-1, -1], [1, -1], [-1, 1], [1, 1]];
            let vertices = res.create_vertices(bytemuck::cast_slice(&corners), 4, 4)?;
            let indexes = res.quad_indexes()?;
            let mesh = res.create_mesh(&MeshDesc {
                program,
                projection_variant: variant,
                extra_defines: &[],
                paint_attributes: None,
                color_mode: ColorMode::AlphaBlended,
                cull_face_mode: CullFaceMode::DISABLED,
                draw_mode: DrawMode::Triangles,
                vertex_bindings: &[VertexBinding {
                    buffer: &vertices,
                    stride: 4,
                    first_vertex: 0,
                    attributes: &[VertexAttribute::new("corner", AttributeFormat::Short2, 0)],
                }],
                vertex_count: 4,
                instance_bindings: &[],
                indexes: &indexes,
                ranges: &[DrawRange::indexes(6)],
                textures: &[],
            })?;
            self.0 = Some((variant, mesh));
        }
        self.0
            .as_ref()
            .map(|(_, mesh)| mesh)
            .ok_or_else(|| Error::invalid_state("missing fullscreen quad mesh"))
    }
}

pub(crate) fn draw(
    draws: &mut Draws<'_>,
    program: &Program,
    mesh: &Mesh,
    props: &[u8],
) -> Result<()> {
    let mut main = draws.main();
    main.set_block(program, "props", props)?;
    main.push(
        mesh,
        DrawOptions {
            depth: DepthMode::Off,
            ..DrawOptions::default()
        },
        &[],
    )
}

fn dot(a: [f64; 3], b: [f64; 3]) -> f64 {
    a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
}

fn cross(a: [f64; 3], b: [f64; 3]) -> [f64; 3] {
    [
        a[1] * b[2] - a[2] * b[1],
        a[2] * b[0] - a[0] * b[2],
        a[0] * b[1] - a[1] * b[0],
    ]
}

fn scale(v: [f64; 3], s: f64) -> [f64; 3] {
    [v[0] * s, v[1] * s, v[2] * s]
}

fn normalize(v: [f64; 3]) -> [f64; 3] {
    let len = dot(v, v).sqrt();
    if len > 1e-12 {
        scale(v, 1.0 / len)
    } else {
        [0.0, 0.0, 1.0]
    }
}

#[cfg(test)]
mod tests {
    use std::sync::OnceLock;

    use super::{Clock, GlobeRays};

    /// Builds a simple right-handed anchor-relative perspective matrix looking from `(0, 0, d)`
    /// toward the origin, mapping `offset = P - anchor` into clip space.
    fn perspective_looking_at_origin(
        eye_z: f32,
        anchor: [f32; 3],
        f: f32,
        aspect: f32,
    ) -> [f32; 16] {
        // clip = M_world * (offset + anchor, 1)
        let sx = f / aspect;
        let sy = f;
        [
            sx,
            0.0,
            0.0,
            0.0,
            0.0,
            sy,
            0.0,
            0.0,
            0.0,
            0.0,
            -1.0,
            -1.0,
            sx * anchor[0],
            sy * anchor[1],
            eye_z - anchor[2],
            eye_z - anchor[2],
        ]
    }

    #[test]
    fn ray_hits_projected_point_at_any_ndc() {
        let anchor = [0.2, -0.3, (1.0 - 0.04_f32 - 0.09).sqrt()];
        let matrix = perspective_looking_at_origin(3.0, anchor, 2.0, 1.5);
        let globe = GlobeRays::from_projection(&matrix, anchor, 1.0).expect("valid projection");

        // Take a point on the unit sphere and project its anchor-relative offset with `matrix`.
        let p = [0.3_f32, -0.4, (1.0 - 0.09_f32 - 0.16).sqrt()];
        let off = [p[0] - anchor[0], p[1] - anchor[1], p[2] - anchor[2]];
        let cx = matrix[0] * off[0] + matrix[4] * off[1] + matrix[8] * off[2] + matrix[12];
        let cy = matrix[1] * off[0] + matrix[5] * off[1] + matrix[9] * off[2] + matrix[13];
        let cw = matrix[3] * off[0] + matrix[7] * off[1] + matrix[11] * off[2] + matrix[15];
        let (nx, ny) = (cx / cw, cy / cw);

        // Reconstructed ray `eye + cw * (rays * (nx, ny, 1))` must land back on `p`.
        let ray = [
            globe.rays[0] * nx + globe.rays[4] * ny + globe.rays[8],
            globe.rays[1] * nx + globe.rays[5] * ny + globe.rays[9],
            globe.rays[2] * nx + globe.rays[6] * ny + globe.rays[10],
        ];
        for i in 0..3 {
            let hit = globe.eye[i] + cw * ray[i];
            assert!(
                (hit - p[i]).abs() < 1e-4,
                "axis {i}: got {hit}, expected {}",
                p[i]
            );
        }
    }

    #[test]
    fn clock_preserves_phase_across_speed_changes_and_honors_fixed_time() {
        let origin = OnceLock::new();
        let mut clock = Clock::default();
        clock.advance(&origin, Some(0), -1.0, 1.0);
        assert_eq!(clock.seconds(), 0.0);
        clock.advance(&origin, Some(500_000_000), -1.0, 0.0);
        assert!((clock.seconds() - 0.5).abs() < 1e-5);
        // Resuming after a pause does not jump over the paused interval.
        clock.advance(&origin, Some(5_500_000_000), -1.0, 2.0);
        assert!((clock.seconds() - 0.5).abs() < 1e-5);
        clock.advance(&origin, Some(6_000_000_000), -1.0, 2.0);
        assert!((clock.seconds() - 1.5).abs() < 1e-5);
        // A non-negative `time` pins the shader clock deterministically.
        clock.advance(&origin, Some(7_000_000_000), 3.25, 2.0);
        assert_eq!(clock.seconds(), 3.25);
    }
}
