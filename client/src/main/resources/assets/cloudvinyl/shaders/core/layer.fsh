#version 330
#moj_import <minecraft:fog.glsl>
#moj_import <minecraft:dynamictransforms.glsl>
#moj_import <cloudvinyl:stage_depth.glsl>

uniform sampler2D Sampler0;
in vec4 vertexColor;
in vec2 texCoord0;
out vec4 fragColor;

void main() {
    vec4 light = texture(Sampler0, texCoord0) * vertexColor * ColorModulator;
    float d = 1.0 / gl_FragCoord.w;
    fragColor = apply_fog(light, d, d, FogEnvironmentalStart, FogEnvironmentalEnd,
                          FogRenderDistanceStart, FogRenderDistanceEnd, FogColor);
    fragColor.a *= transmission();
}
