#version 330
#moj_import <cloudvinyl:stage_depth.glsl>
#moj_import <minecraft:globals.glsl>
#moj_import <minecraft:fog.glsl>

in vec3 rayDelta;
flat in vec4 lampColor;
flat in vec2 eye;
flat in vec4 optical;
out vec4 fragColor;
const float pupil = 0.148;

// Clip against a half-space defined by value + derivative * t >= 0.
void clipRay(inout vec2 span, float value, float derivative) {
    if (abs(derivative) < 0.000001) {
        if (value < 0.0) span.y = -1.0;
    } else if (derivative > 0.0) span.x = max(span.x, -value / derivative);
    else span.y = min(span.y, -value / derivative);
}

float density(vec3 p, float slope) {
    float radius = max(pupil, pupil + slope * p.y);
    float rr = dot(p.xz, p.xz) / (radius * radius);
    float core = exp2(-6.4 * rr);
    float air = (0.57 * core + 0.43 * core * core * core) * (1.0 - smoothstep(0.6, 1.0, rr));
    return air / (radius * (1.0 + p.y * (0.091 + 0.003 * p.y)));
}

void main() {
    vec3 origin = vec3(0.0, eye);
    vec3 ray = normalize(rayDelta);
    float slope = optical.x;
    vec2 span = vec2(0.0, 310.0);
    clipRay(span, eye.x, ray.y);
    clipRay(span, optical.y - eye.x - optical.w * eye.y, -ray.y - dot(optical.zw, ray.xz));
    if (span.y <= span.x) discard;

    // Analytic intersection with the diverging cone. The emitting plane
    // rejects the other nappe even for a camera looking along the axis.
    float w = pupil + slope * eye.x, dw = slope * ray.y;
    float a = dot(ray.xz, ray.xz) - dw * dw;
    float b = eye.y * ray.z - w * dw;
    float c = eye.y * eye.y - w * w;
    float disc = b * b - a * c;
    if (abs(a) < 0.000001) {
        clipRay(span, -c, -2.0 * b);
    } else if (disc > 0.0) {
        float h = sqrt(disc) / abs(a);
        float centre = -b / a;
        if (a > 0.0) {
            span.x = max(span.x, centre - h);
            span.y = min(span.y, centre + h);
        } else if (ray.y > 0.0) span.x = max(span.x, centre + h);
        else span.y = min(span.y, centre - h);
    } else if (a > 0.0) discard;
    float extent = span.y - span.x;
    if (extent < 0.0001) discard;

    // Evaluate the chord at three points. The shared depth test for
    // foreground transparency is applied once to the integrated light.
    vec3 mid = origin + ray * (0.5 * (span.x + span.y));
    vec3 delta = ray * (extent * 0.38729833);
    float tau = extent * (0.27777778 * (density(mid-delta,slope)+density(mid+delta,slope))
                          + 0.44444444 * density(mid,slope));
    float f = max(0.22, 1.2809 + 1.06 * ray.y);
    float phase = 0.78 + 0.29 / (f * sqrt(f));
    float mist = 0.96 + 0.04 * sin(mid.y * 2.6 + mid.x - GameTime * 1256.637);
    float alpha = 1.0 - exp2(-1.43 * tau * mist * phase * lampColor.a);
    vec3 hue = mix(lampColor.rgb, vec3(1.0), 0.36 * exp2(-0.58 * mid.y));
    float dist = max(0.0, 0.5 * (span.x + span.y));
    fragColor = apply_fog(vec4(hue, alpha), dist, dist, FogEnvironmentalStart, FogEnvironmentalEnd,
                          FogRenderDistanceStart, FogRenderDistanceEnd, vec4(0.0,0.0,0.0,1.0));
    fragColor.a *= transmission();
}
