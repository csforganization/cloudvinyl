package dev.limao.cloudvinyl.client;

import net.minecraft.core.Direction;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class BeamViewTest {
    private static Matrix4f projection(float fov) {
        return new Matrix4f().perspective((float)Math.toRadians(fov),1.6f,.05f,512,true);
    }

    @Test void projectionSnapshotIgnoresHandFovAndDoesNotEditWorldMatrices() {
        var optics=new BeamView();
        var world=projection(92).translate(.045f,-.099f,0);
        var view=new Matrix4f().rotateY(.85f);
        var original=new Matrix4f(world);
        optics.begin(world);
        assertEquals(original,world);
        world.set(projection(70));
        assertTrue(optics.shifted(view));
        var eye=optics.atLens(new Matrix4f());
        assertTrue(view.transformPosition(eye).equals(new Vector3f(-.045f,.099f,0),1e-6f));
        assertEquals(new Matrix4f().rotateY(.85f),view);
        assertEquals(projection(70),world);
    }

    @Test void walkSprintHurtAndTiltMeetTheLensOnAllSixMounts() {
        var optics=new BeamView();
        for (Direction mount:Direction.values()) for (float fov:new float[]{35,70,105})
            for (int i=0;i<32;i++) {
                float stride=(float)(i*Math.PI/16);
                float bob=i<16?.1f:.13f;
                // Keep the aperture on screen, including at the narrow FOV.
                var rotation=new Matrix4f().rotateZ(.21f).rotateX(.16f).rotateY(.46f);
                var sway=new Matrix4f().translate(.5f*(float)Math.sin(stride)*bob,
                        -Math.abs((float)Math.cos(stride)*bob),0)
                    .rotateZ(.02f*(float)Math.sin(stride)).rotateX(.035f);
                var world=projection(fov).mul(sway);
                // Apply the existing camera displacement once, in the pose.
                var pose=new Matrix4f().translation(2,-.62f+.27f*(float)Math.sin(3*stride),-4)
                    .rotate(mount.getRotation()).translate(0,StageOptics.PIVOT,0)
                    .rotateY(stride).rotateX(.65f).translate(0,StageOptics.LENS,0);
                var saved=new Matrix4f(pose);
                optics.begin(world);
                assertTrue(optics.shifted(rotation));
                var eye=optics.atLens(pose);
                // The lens and any point on the ray from the optical centre
                // to that lens must coincide on screen, even at the near proxy.
                var clip=world.mul(rotation).mul(pose);
                var lens=clip.transformProject(new Vector3f());
                var proxy=new Vector3f(eye).mul(1-.2f/eye.length());
                clip.transformProject(proxy);
                assertTrue(Math.abs(lens.x)<1 && Math.abs(lens.y)<1);
                assertEquals(lens.x,proxy.x,8e-5f);
                assertEquals(lens.y,proxy.y,8e-5f);
                assertEquals(saved,pose);
            }
    }

    @Test void invalidLampPoseDoesNotAffectNeighbouringLights() {
        var optics=new BeamView();
        optics.begin(projection(70).translate(.03f,-.12f,0));
        assertTrue(optics.shifted(new Matrix4f()));
        assertNull(optics.atLens(new Matrix4f().scaling(0,1,1)));
        assertTrue(optics.atLens(new Matrix4f()).equals(new Vector3f(-.03f,.12f,0),1e-6f));
    }

    @Test void stillFramesAndInvalidFrustaNeverReuseTheLastStep() {
        var optics=new BeamView();
        var rotation=new Matrix4f().rotateYXZ(.4f,-1.2f,.04f);
        optics.begin(projection(85).translate(0,-.1f,0));
        assertTrue(optics.shifted(rotation));
        for (var p:new Matrix4f[]{projection(85),projection(55).rotateX(.45f),
                new Matrix4f().zero(),new Matrix4f().ortho(-1,1,-1,1,.05f,32)}) {
            optics.begin(p);
            assertFalse(optics.shifted(rotation));
        }
        optics.begin(projection(85).translate(.02f,0,0));
        assertTrue(optics.shifted(rotation));
        assertEquals(.02f,optics.atLens(new Matrix4f()).length(),1e-6f);
    }

    @Test void offCentreAndPortalProjectionsUseTheCorrectOriginForEveryLamp() {
        var optics=new BeamView();
        var view=new Matrix4f().rotateYXZ(.74f,.46f,-.02f);
        var portal=new Matrix4f().translate(-.047f,.097f,0).rotateZ(.8f).scale(.72f,1,1).rotateZ(-.8f);
        var proj=new Matrix4f().frustum(-.06f,.07f,-.04f,.035f,.05f,512,true).mul(portal);
        optics.begin(proj);
        assertTrue(optics.shifted(view));
        for (int n=0;n<64;n++) {
            var lens=new Matrix4f().translation(n-32,n*.1f-1,-3).rotateYXZ(.5f,n*.1f,.76f);
            var expected=new Matrix4f(portal).mul(view).mul(lens).invert().transformPosition(new Vector3f());
            assertTrue(expected.distance(optics.atLens(lens))<2e-5f);
        }
    }
}
