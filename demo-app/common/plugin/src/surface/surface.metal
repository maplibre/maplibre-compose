struct FragmentStage {
    float4 position [[position, invariant]];
    float3 ray;
};

FragmentStage vertex vertexMain(VertexStage in [[stage_in]] MLN_VERTEX_BINDINGS) {
    float2 corner = float2(in.corner);
    float3 ray = (props.rays * float4(corner, 1.0, 0.0)).xyz;
    return { float4(corner, 0.0, 1.0), ray };
}

half4 fragment fragmentMain(FragmentStage in [[stage_in]] MLN_FRAGMENT_BINDINGS) {
    float3 dir = normalize(in.ray);
    float3 eye = props.eye.xyz;
    float b = dot(eye, dir);
    float s_closest = max(0.0, -b);
    float d_perp = length(eye + s_closest * dir);
    float edge = max(fwidth(d_perp), 0.002);
    float mask = 1.0 - smoothstep(1.0 - edge, 1.0 + edge * 0.5, d_perp);
    if (mask <= 0.0) {
        return half4(0.0);
    }

    float disc = max(0.0, 1.0 - d_perp * d_perp);
    float3 n = normalize(eye + max(0.0, -b - sqrt(disc)) * dir);
    float ndotv = max(dot(n, -dir), 0.0);

    float t = props.params.x * 0.38;
    float s = props.params.z;
    float fold = sin(s * (4.0 * n.x + 1.6 * n.y + 2.2 * n.z) + t)
        + 0.52 * cos(s * (5.0 * n.y - 2.4 * n.z) - t - 2.4 * ndotv);
    float film = s * 7.0 * (n.x - n.y + 0.5 * n.z + fold)
        + 3.0 * sin(4.0 * ndotv + t + fold);
    float3 prism = 0.64 + 0.34 * cos(film + float3(0.0, 2.05, 4.25));
    float sheen = 0.5 + 0.5 * cos(2.0 * film + ndotv * 5.0 + t);
    float glint = pow(max(0.0, dot(n, props.light.xyz)), 14.0);
    float flash = pow(0.5 + 0.5 * cos(film - 4.0 * t), 24.0);
    float highlight = props.params.w * (0.23 * sheen + 0.42 * glint + 0.19 * flash);
    float3 color = mix(prism, float3(1.0), clamp(0.13 + highlight, 0.0, 1.0));
    float alpha = props.params.y * mask;
    return half4(float4(color * alpha, alpha));
}
