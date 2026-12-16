struct FragmentInput {
    @location(0) point: vec3<f32>,
    @location(1) tint: vec4<f32>,
};

@fragment
fn main(in: FragmentInput) -> @location(0) vec4<f32> {
    let p = in.point.xy;
    let kind = in.point.z;
    var color = in.tint.rgb;
    var alpha = in.tint.a;
    let r = length(p);
    if (kind < 0.5) {
        alpha *= 1.0 - smoothstep(0.45, 1.0, r);
    } else if (kind < 1.5) {
        alpha *= 1.0 - smoothstep(0.72, 1.0, r + 6.0 * abs(p.x * p.y));
    } else if (kind < 3.5) {
        let phase = 2.6 * p.x + 3.1 * p.y + color.r * 1.7 + sin(5.0 * r - color.r);
        color = vec3<f32>(0.68) + 0.32 * cos(vec3<f32>(phase) + vec3<f32>(0.0, 2.1, 4.2));
        if (kind < 2.5) {
            alpha *= (0.6 + 0.4 * smoothstep(0.65, 0.93, r)) * (1.0 - smoothstep(0.91, 1.0, r));
        } else {
            // Cool reflected light rolls across the dark side of the ocean.
            let wave = sin(9.0 * p.x + 5.0 * p.y + phase) + cos(7.0 * p.y - phase);
            let reflection = 0.055 * (1.0 + 0.5 * wave) * (1.0 - smoothstep(0.5, 0.8, r));
            let d = abs(r - 0.8);
            color = mix(color, vec3<f32>(0.12, 0.74, 1.0), 0.66 * (1.0 - smoothstep(0.55, 0.8, r)));
            alpha *= reflection + 0.60 * exp(-17.0 * d) + 0.40 * exp(-180.0 * d);
        }
    } else if (kind < 4.5) {
        let q = vec2<f32>(abs(p.x), p.y);
        let d = length(vec2<f32>(q.x, q.y + 0.65 * sqrt(q.x) - 0.25));
        color += vec3<f32>(0.45) * (1.0 - smoothstep(0.0, 0.32, length(q - vec2<f32>(0.35, -0.42))));
        alpha *= 1.0 - smoothstep(0.64, 0.75, d);
    } else if (kind < 5.5) {
        // A curtain of light drifts along the entire lower edge of the map.
        let t = color.r * 0.43;
        let y = 0.5 * (1.0 + p.y) * color.b;
        let wave = sin(4.5 * p.x + t) + 0.4 * sin(8.0 * p.x - 1.5 * t + y);
        let hue = 2.7 * p.x + 1.6 * wave + 1.7 * y - t;
        color = vec3<f32>(0.75) + 0.25 * cos(vec3<f32>(hue) + vec3<f32>(0.0, 2.1, 4.2));
        alpha = 0.78 * smoothstep(0.0, 1.25 + 0.22 * wave, y);
    } else if (kind < 6.5) {
        // Thin-film interference on a curved surface. The water layer masks
        // this pass to the land; the rim is drawn over both in a later pass.
        let t = color.r * 0.38;
        let z = sqrt(max(0.0, 1.0 - dot(p,p)));
        let u = p.x * cos(color.g) + z * sin(color.g);
        let v = p.y * cos(color.b) - z * sin(color.b);
        let fold = sin(4.0*u + 1.6*v + t) + 0.52*cos(5.0*v - t - 2.4*z);
        let film = 7.0 * (u - v + fold) + 3.0 * sin(4.0*z + t + fold);
        let prism = vec3<f32>(0.64) + 0.34 * cos(vec3<f32>(film) + vec3<f32>(0.0, 2.05, 4.25));
        let sheen = 0.5 + 0.5 * cos(2.0*film + z*5.0 + t);
        let glint = pow(max(0.0, 0.8*z - 0.36*p.x - 0.48*p.y), 14.0);
        let flash = pow(0.5 + 0.5 * cos(film - 4.0 * t), 24.0);
        color = mix(prism, vec3<f32>(1.0), 0.13 + 0.23*sheen + 0.42*glint + 0.19*flash);
        alpha *= 1.0 - smoothstep(0.986, 1.0, r);
    } else {
        alpha *= exp(-5.0 * dot(p,p));
    }
    return vec4<f32>(color * alpha, alpha);
}
