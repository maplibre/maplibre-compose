struct FragmentStage {
    float4 position [[position, invariant]];
    float3 point;
    float4 tint;
};

FragmentStage vertex vertexMain(VertexStage in [[stage_in]] MLN_VERTEX_BINDINGS) {
    float2 corner = float2(in.corner);
    float2 extent = float2(in.sprite.z, in.sprite.w == 5.0 ? in.tint.y : in.sprite.z);
    float2 p = in.sprite.xy + corner * extent;
    float2 clip = p / paintParams.units_to_pixels + float2(-1.0, 1.0);
    return {float4(clip, 0.0, 1.0), float3(corner, in.sprite.w), in.tint};
}

half4 fragment fragmentMain(FragmentStage in [[stage_in]] MLN_FRAGMENT_BINDINGS) {
    float2 p = in.point.xy;
    float kind = in.point.z;
    float3 color = in.tint.rgb;
    float alpha = in.tint.a;
    float r = length(p);
    if (kind < 0.5) {
        alpha *= 1.0 - smoothstep(0.45, 1.0, r);
    } else if (kind < 1.5) {
        alpha *= 1.0 - smoothstep(0.72, 1.0, r + 6.0 * abs(p.x * p.y));
    } else if (kind < 3.5) {
        float phase = 2.6 * p.x + 3.1 * p.y + color.r * 1.7 + sin(5.0 * r - color.r);
        color = 0.68 + 0.32 * cos(phase + float3(0.0, 2.1, 4.2));
        if (kind < 2.5) {
            alpha *= (0.6 + 0.4 * smoothstep(0.65, 0.93, r)) * (1.0 - smoothstep(0.91, 1.0, r));
        } else {
            // Cool reflected light rolls across the dark side of the ocean.
            float wave = sin(9.0 * p.x + 5.0 * p.y + phase) + cos(7.0 * p.y - phase);
            float reflection = 0.055 * (1.0 + 0.5 * wave) * (1.0 - smoothstep(0.5, 0.8, r));
            float d = abs(r - 0.8);
            color = mix(color, float3(0.12, 0.74, 1.0), 0.66 * (1.0 - smoothstep(0.55, 0.8, r)));
            alpha *= reflection + 0.60 * exp(-17.0 * d) + 0.40 * exp(-180.0 * d);
        }
    } else if (kind < 4.5) {
        float2 q = float2(abs(p.x), p.y);
        float d = length(float2(q.x, q.y + 0.65 * sqrt(q.x) - 0.25));
        color += 0.45 * (1.0 - smoothstep(0.0, 0.32, length(q - float2(0.35, -0.42))));
        alpha *= 1.0 - smoothstep(0.64, 0.75, d);
    } else if (kind < 5.5) {
        // A curtain of light drifts along the entire lower edge of the map.
        float t = color.r * 0.43;
        float y = 0.5 * (1.0 + p.y) * color.b;
        float wave = sin(4.5 * p.x + t) + 0.4 * sin(8.0 * p.x - 1.5 * t + y);
        float hue = 2.7 * p.x + 1.6 * wave + 1.7 * y - t;
        color = 0.75 + 0.25 * cos(hue + float3(0.0, 2.1, 4.2));
        alpha = 0.78 * smoothstep(0.0, 1.25 + 0.22 * wave, y);
    } else if (kind < 6.5) {
        // Thin-film interference on a curved surface. The water layer masks
        // this pass to the land; the rim is drawn over both in a later pass.
        float t = color.r * 0.38;
        float z = sqrt(max(0.0, 1.0 - dot(p,p)));
        float u = p.x * cos(color.g) + z * sin(color.g);
        float v = p.y * cos(color.b) - z * sin(color.b);
        float fold = sin(4.0*u + 1.6*v + t) + 0.52*cos(5.0*v - t - 2.4*z);
        float film = 7.0 * (u - v + fold) + 3.0 * sin(4.0*z + t + fold);
        float3 prism = 0.64 + 0.34 * cos(film + float3(0.0, 2.05, 4.25));
        float sheen = 0.5 + 0.5 * cos(2.0*film + z*5.0 + t);
        float glint = pow(max(0.0, 0.8*z - 0.36*p.x - 0.48*p.y), 14.0);
        float flash = pow(0.5 + 0.5 * cos(film - 4.0 * t), 24.0);
        color = mix(prism, float3(1.0), 0.13 + 0.23*sheen + 0.42*glint + 0.19*flash);
        alpha *= 1.0 - smoothstep(0.986, 1.0, r);
    } else {
        alpha *= exp(-5.0 * dot(p,p));
    }
    return half4(float4(color * alpha, alpha));
}
