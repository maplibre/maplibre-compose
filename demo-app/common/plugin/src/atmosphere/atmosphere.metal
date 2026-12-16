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
    float s_closest = max(0.0, -dot(eye, dir));
    float3 closest = eye + s_closest * dir;
    float d_perp = length(closest);

    float3 q = closest / max(d_perp, 1.0);
    float t = props.params.x;
    float phase = 2.6 * q.x + 3.1 * q.y + 1.9 * q.z + t * 1.7 + sin(4.0 * d_perp - t);
    float3 rim = 0.68 + 0.32 * cos(phase + float3(0.0, 2.1, 4.2));

    // Subtle reflected light rolls across the globe interior.
    float interior = 1.0 - smoothstep(0.65, 1.0, d_perp);
    float wave = sin(9.0 * q.x + 5.0 * q.y + phase) + cos(7.0 * q.y - 6.0 * q.z - phase);
    float reflection = props.params.w * 0.055 * (1.0 + 0.5 * wave) * interior;

    float d = abs(d_perp - 1.0) / max(props.params.z, 0.15);
    float rate = d_perp < 1.0 ? 16.0 : 12.0;
    float halo = 0.60 * exp(-rate * d) + 0.40 * exp(-140.0 * d);

    float3 color = mix(rim, props.tint.rgb, 0.66 * (1.0 - smoothstep(0.7, 1.0, d_perp)));
    float alpha = clamp(reflection + halo, 0.0, 1.0) * props.params.y;
    return half4(float4(color * alpha, alpha));
}
