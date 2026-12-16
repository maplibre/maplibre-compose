@fragment
fn main(@location(0) ray: vec3<f32>) -> @location(0) vec4<f32> {
    let dir = normalize(ray);
    let eye = props.eye.xyz;
    let b = dot(eye, dir);
    let s_closest = max(0.0, -b);
    let d_perp = length(eye + s_closest * dir);
    let edge = max(fwidth(d_perp), 0.002);
    let mask = 1.0 - smoothstep(1.0 - edge, 1.0 + edge * 0.5, d_perp);
    if (mask <= 0.0) {
        return vec4<f32>(0.0);
    }

    let disc = max(0.0, 1.0 - d_perp * d_perp);
    let n = normalize(eye + max(0.0, -b - sqrt(disc)) * dir);
    let ndotv = max(dot(n, -dir), 0.0);

    let t = props.params.x * 0.38;
    let s = props.params.z;
    let fold = sin(s * (4.0 * n.x + 1.6 * n.y + 2.2 * n.z) + t)
        + 0.52 * cos(s * (5.0 * n.y - 2.4 * n.z) - t - 2.4 * ndotv);
    let film = s * 7.0 * (n.x - n.y + 0.5 * n.z + fold)
        + 3.0 * sin(4.0 * ndotv + t + fold);
    let prism = vec3<f32>(0.64) + 0.34 * cos(vec3<f32>(film) + vec3<f32>(0.0, 2.05, 4.25));
    let sheen = 0.5 + 0.5 * cos(2.0 * film + ndotv * 5.0 + t);
    let glint = pow(max(0.0, dot(n, props.light.xyz)), 14.0);
    let flash = pow(0.5 + 0.5 * cos(film - 4.0 * t), 24.0);
    let highlight = props.params.w * (0.23 * sheen + 0.42 * glint + 0.19 * flash);
    let color = mix(prism, vec3<f32>(1.0), clamp(0.13 + highlight, 0.0, 1.0));
    let alpha = props.params.y * mask;
    return vec4<f32>(color * alpha, alpha);
}
