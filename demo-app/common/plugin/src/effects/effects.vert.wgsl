struct VertexOutput {
    @builtin(position) position: vec4<f32>,
    @location(0) point: vec3<f32>,
    @location(1) tint: vec4<f32>,
};

@vertex
fn main(in: VertexInput) -> VertexOutput {
    let corner = vec2<f32>(in.corner);
    let extent = vec2<f32>(in.sprite.z, select(in.sprite.z, in.tint.y, in.sprite.w == 5.0));
    let p = in.sprite.xy + corner * extent;
    let clip = p / paintParams.units_to_pixels + vec2<f32>(-1.0, 1.0);
    return VertexOutput(vec4<f32>(clip, 0.0, 1.0), vec3<f32>(corner, in.sprite.w), in.tint);
}
