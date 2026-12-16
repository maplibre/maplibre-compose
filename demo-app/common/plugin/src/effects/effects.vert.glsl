MLN_LOC(0) out highp vec3 v_point;
MLN_LOC(1) out highp vec4 v_tint;

void main() {
    highp vec2 corner = vec2(a_corner);
    highp vec2 extent = vec2(a_sprite.z, a_sprite.w == 5.0 ? a_tint.y : a_sprite.z);
    highp vec2 p = a_sprite.xy + corner * extent;
    gl_Position = vec4(p / paintParams.units_to_pixels + vec2(-1.0, 1.0), 0.0, 1.0);
    v_point = vec3(corner, a_sprite.w);
    v_tint = a_tint;
}
