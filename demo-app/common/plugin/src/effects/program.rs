use super::Shape;
use mln_plugin::{
    AttributeDesc, AttributeFormat, ColorMode, CullFaceMode, DrawMode, DrawRange, GlslEsSource,
    GlslSource, Host, Mesh, MeshDesc, MslSource, PrepareCx, Program, ProgramDesc,
    ProjectionUniforms, ProjectionVariant, Result, ShaderStages, VertexAttribute, VertexBinding,
    VertexBuffer, WgslSource,
};

pub(super) fn create(host: &Host<'_>) -> Result<Program> {
    let vertex = include_str!("effects.vert.glsl");
    let fragment = include_str!("effects.frag.glsl");
    host.create_program(&ProgramDesc {
        name: "MapEffectsShader",
        buffers: &[],
        paint_params: Some(ShaderStages::Vertex),
        projection: ProjectionUniforms::None,
        attributes: &[AttributeDesc::new("corner", AttributeFormat::Short2)],
        instance_attributes: &[
            AttributeDesc::new("sprite", AttributeFormat::Float4),
            AttributeDesc::new("tint", AttributeFormat::Float4),
        ],
        textures: &[],
        properties: &[],
        wgsl: Some(WgslSource {
            vertex: include_str!("effects.vert.wgsl"),
            fragment: include_str!("effects.frag.wgsl"),
            prelude: "",
        }),
        msl: Some(MslSource {
            vertex_main_function: "vertexMain",
            fragment_main_function: "fragmentMain",
            source: include_str!("effects.metal"),
            fast_math: true,
        }),
        glsl: Some(GlslSource { vertex, fragment }),
        glsl_es: Some(GlslEsSource {
            vertex,
            fragment,
            member_precisions: &[],
            attribute_precisions: &[],
            highp_samplers: &[],
        }),
    })
}

#[derive(Default)]
pub(super) struct Batch {
    sprites: Vec<[f32; 8]>,
    gpu: Option<(ProjectionVariant, usize, VertexBuffer, Mesh)>,
}

impl Batch {
    pub(super) fn clear(&mut self) {
        self.sprites.clear();
    }

    pub(super) fn sprite(
        &mut self,
        [x, y]: [f32; 2],
        radius: f32,
        [r, g, b, a]: [f32; 4],
        shape: Shape,
    ) {
        self.sprites
            .push([x, y, radius, shape as u32 as f32, r, g, b, a]);
    }

    pub(super) fn upload(
        &mut self,
        cx: &mut PrepareCx<'_, ()>,
        program: &Program,
    ) -> Result<Option<&Mesh>> {
        let n = self.sprites.len();
        if n == 0 {
            return Ok(None);
        }
        let variant = cx.projection_variant();
        let mut res = cx.resources();
        let data = bytemuck::cast_slice(&self.sprites);
        if !matches!(&self.gpu, Some((v, count, buffer, _)) if *v == variant && *count == n && res.update_vertices(buffer, data))
        {
            let corners: [[i16; 2]; 4] = [[-1, -1], [1, -1], [-1, 1], [1, 1]];
            let quad = res.create_vertices(bytemuck::cast_slice(&corners), 4, 4)?;
            let indices = res.quad_indexes()?;
            let buffer = res.create_dynamic_vertices(data, n, 32)?;
            let mesh = res.create_mesh(&MeshDesc {
                program,
                projection_variant: variant,
                extra_defines: &[],
                paint_attributes: None,
                color_mode: ColorMode::AlphaBlended,
                cull_face_mode: CullFaceMode::DISABLED,
                draw_mode: DrawMode::Triangles,
                vertex_bindings: &[VertexBinding {
                    buffer: &quad,
                    stride: 4,
                    first_vertex: 0,
                    attributes: &[VertexAttribute::new("corner", AttributeFormat::Short2, 0)],
                }],
                vertex_count: 4,
                instance_bindings: &[VertexBinding {
                    buffer: &buffer,
                    stride: 32,
                    first_vertex: 0,
                    attributes: &[
                        VertexAttribute::new("sprite", AttributeFormat::Float4, 0),
                        VertexAttribute::new("tint", AttributeFormat::Float4, 16),
                    ],
                }],
                indexes: &indices,
                ranges: &[DrawRange {
                    instance_count: n as u32,
                    ..DrawRange::indexes(6)
                }],
                textures: &[],
            })?;
            self.gpu = Some((variant, n, buffer, mesh));
        }
        Ok(self.gpu.as_ref().map(|(_, _, _, mesh)| mesh))
    }
}
