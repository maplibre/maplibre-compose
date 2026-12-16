MLN_LOC(0) in highp vec3 v_ray;

void main() {
    highp vec3 dir = normalize(v_ray);
    highp vec3 eye = props.eye.xyz;
    highp float b = dot(eye, dir);
    highp float s_closest = max(0.0, -b);
    highp float d_perp = length(eye + s_closest * dir);
    highp float edge = max(fwidth(d_perp), 0.002);
    highp float mask = 1.0 - smoothstep(1.0 - edge, 1.0 + edge * 0.5, d_perp);
    if (mask <= 0.0) {
        fragColor = vec4(0.0);
        return;
    }

    highp float disc = max(0.0, 1.0 - d_perp * d_perp);
    highp vec3 n = normalize(eye + max(0.0, -b - sqrt(disc)) * dir);
    highp float ndotv = max(dot(n, -dir), 0.0);

    highp float t = props.params.x * 0.38;
    highp float s = props.params.z;
    highp float fold = sin(s * (4.0 * n.x + 1.6 * n.y + 2.2 * n.z) + t)
        + 0.52 * cos(s * (5.0 * n.y - 2.4 * n.z) - t - 2.4 * ndotv);
    highp float film = s * 7.0 * (n.x - n.y + 0.5 * n.z + fold)
        + 3.0 * sin(4.0 * ndotv + t + fold);
    highp vec3 prism = 0.64 + 0.34 * cos(film + vec3(0.0, 2.05, 4.25));
    highp float sheen = 0.5 + 0.5 * cos(2.0 * film + ndotv * 5.0 + t);
    highp float glint = pow(max(0.0, dot(n, props.light.xyz)), 14.0);
    highp float flash = pow(0.5 + 0.5 * cos(film - 4.0 * t), 24.0);
    highp float highlight = props.params.w * (0.23 * sheen + 0.42 * glint + 0.19 * flash);
    highp vec3 color = mix(prism, vec3(1.0), clamp(0.13 + highlight, 0.0, 1.0));
    highp float alpha = props.params.y * mask;
    fragColor = vec4(color * alpha, alpha);
}
