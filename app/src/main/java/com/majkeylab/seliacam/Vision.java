package com.majkeylab.seliacam;

import android.content.Context;

import com.google.mediapipe.framework.image.ByteBufferExtractor;
import com.google.mediapipe.framework.image.ByteBufferImageBuilder;
import com.google.mediapipe.framework.image.MPImage;
import com.google.mediapipe.tasks.components.containers.Category;
import com.google.mediapipe.tasks.components.containers.NormalizedLandmark;
import com.google.mediapipe.tasks.core.BaseOptions;
import com.google.mediapipe.tasks.vision.core.RunningMode;
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker;
import com.google.mediapipe.tasks.vision.gesturerecognizer.GestureRecognizer;
import com.google.mediapipe.tasks.vision.imagesegmenter.ImageSegmenter;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

import static com.majkeylab.seliacam.Motion.Trigger;

/** Only accessed on the vision worker on Android 7+. No frames leave this process. */
@androidx.annotation.RequiresApi(24)
final class Vision implements AutoCloseable {
    private final Context context;
    private final Motion config;
    private final Signals signals;
    private GestureRecognizer hands;
    private FaceLandmarker faces;
    private ImageSegmenter segmenter;
    private long nextFace;

    Vision(Context context, Motion config) {
        this.context = context;
        this.config = config;
        signals = new Signals(config.bindings.keySet());
    }

    private static BaseOptions model(String name) {
        return BaseOptions.builder().setModelAssetPath(name).build();
    }

    Trigger recognize(ByteBuffer rgba, int w, int h, long now) {
        try (MPImage image = new ByteBufferImageBuilder(rgba, w, h, MPImage.IMAGE_FORMAT_RGBA).build()) {
            if (config.hands) {
                Trigger t = hand(image, now);
                if (t != null) return t;
            }
            if (config.face && now >= nextFace) {
                nextFace = now + 140;
                return face(image, now);
            }
            return null;
        }
    }

    private Trigger hand(MPImage image, long now) {
        if (hands == null) hands = GestureRecognizer.createFromOptions(context,
                GestureRecognizer.GestureRecognizerOptions.builder()
                        .setBaseOptions(model("gesture_recognizer.task")).setRunningMode(RunningMode.VIDEO).build());
        var result = hands.recognizeForVideo(image, now);
        if (result.landmarks().isEmpty()) return signals.hand(now, "", 0, -1);
        List<NormalizedLandmark> points = result.landmarks().get(0);
        float span = Math.max(distance(points, 0, 9, image), distance(points, 5, 17, image));
        float gap = span < 12 ? -1 : distance(points, 4, 12, image) / span;
        if (result.gestures().isEmpty() || result.gestures().get(0).isEmpty())
            return signals.hand(now, "", 0, gap);
        Category best = result.gestures().get(0).get(0);
        return signals.hand(now, best.categoryName(), best.score(), gap);
    }

    private static float distance(List<NormalizedLandmark> points, int a, int b, MPImage image) {
        return (float)Math.hypot((points.get(a).x() - points.get(b).x()) * image.getWidth(),
                (points.get(a).y() - points.get(b).y()) * image.getHeight());
    }

    private Trigger face(MPImage image, long now) {
        if (faces == null) faces = FaceLandmarker.createFromOptions(context,
                FaceLandmarker.FaceLandmarkerOptions.builder().setBaseOptions(model("face_landmarker.task"))
                        .setRunningMode(RunningMode.VIDEO).setOutputFaceBlendshapes(true).build());
        var scores = faces.detectForVideo(image, now).faceBlendshapes();
        float smile = 0, left = 0, right = 0, jaw = 0, brow = 0;
        if (scores.isPresent() && !scores.get().isEmpty()) {
            for (Category category : scores.get().get(0)) {
                float v = category.score();
                switch (category.categoryName()) {
                    case "mouthSmileLeft", "mouthSmileRight" -> smile += .5f * v;
                    case "eyeBlinkLeft" -> left = v;
                    case "eyeBlinkRight" -> right = v;
                    case "jawOpen" -> jaw = v;
                    case "browInnerUp" -> brow = v;
                }
            }
        }
        return signals.face(now, smile, left, right, jaw, brow);
    }

    void segment(Background background, ByteBuffer rgba, int w, int h) {
        if (segmenter == null) segmenter = ImageSegmenter.createFromOptions(context,
                ImageSegmenter.ImageSegmenterOptions.builder().setBaseOptions(model("selfie_segmenter.tflite"))
                        .setOutputCategoryMask(false).setOutputConfidenceMasks(true).build());
        try (MPImage image = new ByteBufferImageBuilder(rgba, w, h, MPImage.IMAGE_FORMAT_RGBA).build();
             MPImage mask = segmenter.segment(image).confidenceMasks().get().get(0)) {
            if (mask.getWidth() != w || mask.getHeight() != h) throw new IllegalStateException("Mask dimensions");
            background.update(rgba, ByteBufferExtractor.extract(mask).order(ByteOrder.nativeOrder()).asFloatBuffer());
        }
    }

    @Override public void close() {
        if (segmenter != null) segmenter.close();
        if (faces != null) faces.close();
        if (hands != null) hands.close();
    }
}
