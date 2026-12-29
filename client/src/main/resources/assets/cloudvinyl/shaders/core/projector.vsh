#version 330
#moj_import <minecraft:dynamictransforms.glsl>
#moj_import <minecraft:projection.glsl>

in vec3 Position;
in vec4 Color;
in vec2 UV0;
in ivec2 UV2;
out vec4 uvqDepth;
out vec4 tint;

void main() {
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
    tint = Color * ColorModulator;
    // Projector width and offset are affine on the receiver. Divide only
    // after interpolation, so the texture is continuous across diagonals.
    if (UV2.x < 0) {
        float d = float(-1 - UV2.x) * (1.0 / 240.0);
        float q = 0.148 + d * (float(UV2.y) * (1.0 / 65536.0));
        uvqDepth = vec4(UV0 * q, q, d);
    } else {
        // Axis-aligned and clipped tiles already carry finished UVs.
        uvqDepth = vec4(UV0, 1.0, 0.0);
    }
}
