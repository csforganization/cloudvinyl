#version 330
#moj_import <cloudvinyl:stage_depth.glsl>
#moj_import <minecraft:fog.glsl>

uniform sampler2D Sampler0;
in vec4 uvqDepth;
in vec4 tint;
out vec4 fragColor;

void main() {
    vec4 light = tint * texture(Sampler0, uvqDepth.xy / uvqDepth.z);
    light.a /= 1.0 + 0.0019 * uvqDepth.w * uvqDepth.w;
    float d = 1.0 / gl_FragCoord.w;
    fragColor = apply_fog(light, d, d, FogEnvironmentalStart, FogEnvironmentalEnd,
                          FogRenderDistanceStart, FogRenderDistanceEnd, FogColor);
    fragColor.a *= transmission();
}
