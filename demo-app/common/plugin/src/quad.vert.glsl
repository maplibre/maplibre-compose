MLN_LOC(0) out highp vec3 v_ray;

void main() {
    highp vec2 corner = vec2(a_corner);
    v_ray = (props.rays * vec4(corner, 1.0, 0.0)).xyz;
    gl_Position = vec4(corner, 0.0, 1.0);
}
