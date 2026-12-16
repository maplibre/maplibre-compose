@fragment
fn main(@location(0) ray: vec3<f32>) -> @location(0) vec4<f32> {
    let dir = normalize(ray);
    let eye = props.eye.xyz;
    let s_closest = max(0.0, -dot(eye, dir));
    let closest = eye + s_closest * dir;
    let d_perp = length(closest);

    let q = closest / max(d_perp, 1.0);
    let t = props.params.x;
    let phase = 2.6 * q.x + 3.1 * q.y + 1.9 * q.z + t * 1.7 + sin(4.0 * d_perp - t);
    let rim = vec3<f32>(0.68) + 0.32 * cos(vec3<f32>(phase) + vec3<f32>(0.0, 2.1, 4.2));

    // Subtle reflected light rolls across the globe interior.
    let interior = 1.0 - smoothstep(0.65, 1.0, d_perp);
    let wave = sin(9.0 * q.x + 5.0 * q.y + phase) + cos(7.0 * q.y - 6.0 * q.z - phase);
    let reflection = props.params.w * 0.055 * (1.0 + 0.5 * wave) * interior;

    let d = abs(d_perp - 1.0) / max(props.params.z, 0.15);
    let rate = select(12.0, 16.0, d_perp < 1.0);
    let halo = 0.60 * exp(-rate * d) + 0.40 * exp(-140.0 * d);

    let color = mix(rim, props.tint.rgb, 0.66 * (1.0 - smoothstep(0.7, 1.0, d_perp)));
    let alpha = clamp(reflection + halo, 0.0, 1.0) * props.params.y;
    return vec4<f32>(color * alpha, alpha);
}
