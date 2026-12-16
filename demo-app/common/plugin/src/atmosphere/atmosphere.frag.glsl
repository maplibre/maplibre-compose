MLN_LOC(0) in highp vec3 v_ray;

void main() {
    highp vec3 dir = normalize(v_ray);
    highp vec3 eye = props.eye.xyz;
    highp float s_closest = max(0.0, -dot(eye, dir));
    highp vec3 closest = eye + s_closest * dir;
    highp float d_perp = length(closest);

    highp vec3 q = closest / max(d_perp, 1.0);
    highp float t = props.params.x;
    highp float phase = 2.6 * q.x + 3.1 * q.y + 1.9 * q.z + t * 1.7 + sin(4.0 * d_perp - t);
    highp vec3 rim = 0.68 + 0.32 * cos(phase + vec3(0.0, 2.1, 4.2));

    // Subtle reflected light rolls across the globe interior.
    highp float interior = 1.0 - smoothstep(0.65, 1.0, d_perp);
    highp float wave = sin(9.0 * q.x + 5.0 * q.y + phase) + cos(7.0 * q.y - 6.0 * q.z - phase);
    highp float reflection = props.params.w * 0.055 * (1.0 + 0.5 * wave) * interior;

    highp float d = abs(d_perp - 1.0) / max(props.params.z, 0.15);
    highp float rate = d_perp < 1.0 ? 16.0 : 12.0;
    highp float halo = 0.60 * exp(-rate * d) + 0.40 * exp(-140.0 * d);

    highp vec3 color = mix(rim, props.tint.rgb, 0.66 * (1.0 - smoothstep(0.7, 1.0, d_perp)));
    highp float alpha = clamp(reflection + halo, 0.0, 1.0) * props.params.y;
    fragColor = vec4(color * alpha, alpha);
}
