package com.lingluren.yikatong.terminal;

import com.baidu.idl.main.facesdk.FaceInfo;
import com.baidu.idl.main.facesdk.model.BDFaceOcclusion;
import com.example.datalibrary.threshold.BaseConfig;

/** Uploaded portraits only. Camera frames always use the live quality and liveness checks. */
final class TerminalPhotoQuality {
    private TerminalPhotoQuality() {}

    // The platform's photo issue filter and rejection cache use these reasons.
    static final String POSE = "人脸角度过大，请更换正面照";
    static final String BLUR = "人脸照片模糊，请重新拍摄";
    static final String LIGHT = "人脸光照不足，请更换明亮照片";
    static final String OCCLUSION = "人脸存在遮挡或质量检测未通过，请露出完整五官";

    private static final int MAX_ROLL = 35;
    private static final float MIN_LIGHT = .75f;
    private static final float MAX_CONTOUR = .85f;

    private static boolean factoryQuality(BaseConfig c) {
        return c.getGesture() == 30 && c.getBlur() == .8f && c.getIllumination() == .8f
            && c.getLeftEye() == .8f && c.getRightEye() == .8f && c.getNose() == .8f
            && c.getMouth() == .8f && c.getLeftCheek() == .8f && c.getRightCheek() == .8f
            && c.getChinContour() == .8f;
    }

    private static boolean unit(float score) {
        return score >= 0 && score <= 1;
    }

    private static boolean measured(BDFaceOcclusion o) {
        return o != null && unit(o.leftEye) && unit(o.rightEye) && unit(o.nose)
            && unit(o.mouth) && unit(o.leftCheek) && unit(o.rightCheek) && unit(o.chin);
    }

    static String rejection(FaceInfo f, BaseConfig c) {
        if (f == null) return OCCLUSION;
        float yaw = Math.abs(f.yaw), pitch = Math.abs(f.pitch), roll = Math.abs(f.roll);
        if (!(yaw <= c.getGesture() && pitch <= c.getGesture() && roll <= 180)) return POSE;
        boolean tilted = roll > c.getGesture();
        boolean dark = f.illum < c.getIllumination();
        BDFaceOcclusion o = f.occlusion;
        if (!unit(f.bluriness) || !(f.bluriness <= c.getBlur())) return tilted ? POSE : BLUR;
        if (!(f.illum >= 0 && f.illum < Float.POSITIVE_INFINITY) || !unit(c.getIllumination())) return LIGHT;
        if (!measured(o) || !(o.leftEye <= c.getLeftEye() && o.rightEye <= c.getRightEye()
                && o.nose <= c.getNose() && o.mouth <= c.getMouth())) {
            return tilted ? POSE : dark ? LIGHT : OCCLUSION;
        }
        boolean left = !(o.leftCheek <= c.getLeftCheek()), right = !(o.rightCheek <= c.getRightCheek());
        boolean chin = !(o.chin <= c.getChinContour());
        if (!tilted && !dark && !left && !right && !chin) return null;

        // One small deviation at most. Never compensate for side views, blurred
        // photos, obscured features, or explicit operator quality settings.
        String reason = tilted ? POSE : dark ? LIGHT : OCCLUSION;
        if (!factoryQuality(c) || yaw > 20 || pitch > 20 || f.bluriness > .5f
                || o.leftEye > .6f || o.rightEye > .6f || o.nose > .6f || o.mouth > .6f) return reason;
        if (roll > (tilted ? MAX_ROLL : 20) || f.illum < (dark ? MIN_LIGHT : .8f)
                || o.leftCheek > (left ? MAX_CONTOUR : .6f)
                || o.rightCheek > (right ? MAX_CONTOUR : .6f)
                || o.chin > (chin ? MAX_CONTOUR : .6f)) return reason;
        int issues = (tilted ? 1 : 0) + (dark ? 1 : 0) + (left ? 1 : 0) + (right ? 1 : 0) + (chin ? 1 : 0);
        return issues == 1 ? null : reason;
    }
}
