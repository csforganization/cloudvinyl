#ifdef CLOUDVINYL_DEPTH
uniform sampler2D Sampler1;
float transmission() {
    float surface = texelFetch(Sampler1, ivec2(gl_FragCoord.xy), 0).r;
#ifdef CLOUDVINYL_RECEIVER
    // A recess can fall entirely between two of the visibility rays.
    // Reverse Z: a smaller depth means the floor is *behind* the decal.
    // Reject floating light using the existing depth tap. Allow for the
    // projection bias, steep gradients, and depth quantisation at distance.
    float dz = gl_FragCoord.z - surface;
    float tolerance = 0.0035 * gl_FragCoord.w * gl_FragCoord.w
                    + 1.5 * fwidth(gl_FragCoord.z) + 0.0000001;
    if (dz > tolerance) return 1.0 - smoothstep(tolerance, 2.0 * tolerance, dz);
#endif
    return surface > gl_FragCoord.z + 0.0000001 ? 0.56 : 1.0;
}
#else
float transmission() { return 1.0; }
#endif
