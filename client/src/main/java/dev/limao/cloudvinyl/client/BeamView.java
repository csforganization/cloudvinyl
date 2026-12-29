package dev.limao.cloudvinyl.client;

import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;

/** Render-thread scratch. The pose is already relative to the extracted
 * camera (including dance motion). Only projection-space motion is missing. */
final class BeamView {
    private final Matrix4f clip=new Matrix4f(),inverse=new Matrix4f();
    private final Vector3f eye=new Vector3f(),local=new Vector3f();

    void begin(Matrix4fc projection) {
        clip.set(projection);
    }

    /** Intersect the planes of the actual world frustum once per lit frame.
     * Rotations and FOV changes alone do not displace the optical centre. */
    boolean shifted(Matrix4fc view) {
        // A parallel projection has no finite optical centre. Intersecting
        // nearly parallel planes can return a huge but finite false position.
        if (clip.m03()==0 && clip.m13()==0 && clip.m23()==0) return false;
        if (clip.m30()==0 && clip.m31()==0 && clip.m33()==0 &&
                view.m30()==0 && view.m31()==0 && view.m32()==0) return false;
        clip.mul(view).perspectiveOrigin(eye);
        return eye.isFinite() && eye.lengthSquared()>1e-14f;
    }

    /** Use the same lamp pose as the submitted vertices, including its mount,
     * pan, tilt and lens translation. The return value is borrowed. */
    Vector3f atLens(Matrix4fc pose) {
        // JOML uses the transpose shortcut for ordinary rigid lamp poses.
        pose.invert(inverse).transformPosition(eye,local);
        return local.isFinite()?local:null;
    }
}
