#version 330
#moj_import <minecraft:dynamictransforms.glsl>
#moj_import <minecraft:projection.glsl>

in vec3 Position;
in vec4 Color;
in vec2 UV0;
in ivec2 UV1;
in ivec2 UV2;
in vec3 Normal;

out vec3 rayDelta;
flat out vec4 lampColor;
flat out vec2 eye;
flat out vec4 optical;

void main() {
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
    // A negative length selects the eye-centred proxy. Its three signs
    // interpolate into the exact view ray, independent of the cube radius.
    if (UV1.y < 0) {
        eye = UV0;
        rayDelta = vec3(UV1.x, UV2);
    } else {
        eye = vec2(UV2) / 192.0;
        rayDelta = vec3(float(UV1.x) / 500.0, UV0);
    }
    lampColor = Color * ColorModulator;
    optical = vec4(0.18 + Normal.z * 0.125, float(abs(UV1.y)) / 240.0, Normal.xy * 4.0);
}
