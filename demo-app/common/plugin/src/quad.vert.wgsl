struct VertexOutput {
    @builtin(position) position: vec4<f32>,
    @location(0) ray: vec3<f32>,
};

@vertex
fn main(in: VertexInput) -> VertexOutput {
    let corner = vec2<f32>(in.corner);
    let ray = (props.rays * vec4<f32>(corner, 1.0, 0.0)).xyz;
    return VertexOutput(vec4<f32>(corner, 0.0, 1.0), ray);
}
