package com.majkeylab.seliacam;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

import static android.opengl.GLES20.*;

/** Draw in the viewer's coordinate system. The receiver still rotates the final video. */
final class MotionLayer {
    private static final String VERTEX = """
        attribute vec2 vertex;
        uniform mat2 toView;
        uniform mediump mat2 toSensor;
        uniform mediump vec4 crop;
        uniform mediump float progress;
        uniform float pointSize;
        uniform mediump int mode;
        varying mediump vec2 at;
        varying mediump vec2 sensor;
        varying mediump vec3 seed;
        varying mediump float opacity;

        vec3 noise(vec2 p) {
            vec3 q = fract(vec3(p.xyx) * vec3(0.1031,0.1030,0.0973));
            q += dot(q, q.yzx + 33.33);
            return fract((q.xxy + q.yzz) * q.zyx);
        }
        void main() {
            gl_Position = vec4(vertex, 0.0, 1.0);
            vec2 raw = vertex * vec2(.5, -.5);
            at = toView * raw + .5;
            opacity = 1.0;
            seed = vec3(0.0);
            if (mode == 0) raw = toSensor * raw;
            if (mode >= 5) {
                at = vertex;
                raw = toSensor * (at - .5);
                seed = noise(vertex * 716.4);
                vec2 pos;
                if (mode == 5) {
                    float age = (progress - (.04 + .50 * (1.0 - vertex.x) + .12 * seed.x)) / .34;
                    float t = clamp(age, 0.0, 1.0);
                    vec2 velocity = vec2(.08 + .31 * seed.y, -.08 - .49 * seed.z);
                    pos = vertex + t * velocity + vec2(.038 * sin(10.0 * t + 6.28 * seed.x), .27*t) * t;
                    opacity = smoothstep(0.0,.07,age) * (1.0 - smoothstep(.40,1.0,age));
                    gl_PointSize = max(1.0, pointSize * (.5 + seed.z) * (1.0 - .78 * t));
                } else {
                    float t = progress * 1.38 - seed.z * .22;
                    pos = vec2(.5, .82) + vec2((seed.x - .5) * 1.58 * t,
                            t * (-2.0 - 1.75 * seed.y + 3.65 * t));
                    pos.x += .03 * sin(seed.y * 20.0 + t * 9.0);
                    opacity = step(0.0,t) * (1.0 - smoothstep(.73,1.0,progress));
                    gl_PointSize = max(2.0, pointSize * (1.0 + seed.y));
                }
                gl_Position.xy = (toSensor * (pos - .5)) * vec2(2.0,-2.0);
            }
            sensor = crop.xy + crop.zw * (raw + .5);
        }
        """;
    private static final String FRAGMENT = Renderer.GRADING + """
        uniform sampler2D plate;
        uniform mediump float progress;
        uniform float aspect;
        uniform mediump vec4 crop;
        uniform mediump mat2 toSensor;
        uniform mediump int mode;
        uniform bool hasPlate;
        varying mediump vec2 at;
        varying mediump vec2 sensor;
        varying mediump vec3 seed;
        varying mediump float opacity;

        float hash(vec2 p) {
            vec2 s = fract(p * vec2(.1031, .0973));
            s += dot(s, s.yx + 19.19);
            return fract((s.x + s.y) * s.x);
        }
        vec4 effectColor() {
            vec4 bg = texture2D(plate, at);
            if (!hasPlate) {
                float stars = smoothstep(.992,1.0,hash(floor(at * vec2(232.,144.))));
                bg = vec4(mix(vec3(.035,.05,.12), vec3(.08,.31,.34), 1.0-at.y) + stars*.42,1.);
            }
            float mask = smoothstep(.08,.85,bg.a);
            if (mode >= 5) {
                vec2 p = gl_PointCoord - .5;
                vec3 rgb;
                float alpha;
                if (mode == 5) {
                    rgb = mix(texture2D(frame,sensor).rgb, vec3(1.,.79,.44), .22 + .42*seed.x);
                    alpha = mask * (1. - smoothstep(.13,.25,dot(p,p)));
                } else {
                    rgb = .62 + .38 * cos(6.28 * (seed.z + vec3(0., .33, .67)));
                    float a = seed.x * 6.28 + progress * 9.0;
                    vec2 r = mat2(cos(a),sin(a),-sin(a),cos(a))*p;
                    alpha = step(abs(r.x),.19+.11*sin(progress*24.+seed.y*6.28))*step(abs(r.y),.4);
                }
                return vec4(rgb,alpha*opacity);
            }
            vec2 square = vec2(aspect,1.);
            float t = progress;
            float coverage;
            vec3 rgb = bg.rgb;
            if (mode == 1) {
                float rank = .04+.50*(1.-at.x)+.12*hash(floor(at*square*112.));
                coverage = smoothstep(rank-.035, rank+.04, t);
                rgb += vec3(.96,.57,.21) * (1.-smoothstep(.0,.07,abs(rank-t)));
            } else if (mode == 2) {
                vec2 grid = square * (135.0 - 116.0*t);
                vec2 tile = floor(at * grid);
                vec2 coord = toSensor * ((tile+.5)/grid-.5) + .5;
                vec3 pixel = texture2D(frame, crop.xy+crop.zw*coord).rgb;
                float rank = hash(tile);
                rgb = mix(pixel, rgb, smoothstep(rank*.55+.22,rank*.55+.45,t));
                coverage = smoothstep(0.,.20,t);
            } else {
                vec2 p = (at - .5) * square;
                float d = length(p) - t * length(square) * .63;
                coverage = 1.0-smoothstep(-.05,.05,d);
                float ring = 1.0-smoothstep(0.,.06,abs(d));
                rgb += ring * vec3(.3,1.,.88);
            }
            return vec4(rgb, mask * coverage);
        }
        void main() {
            if (mode == 0) gl_FragColor = vec4(texture2D(frame, sensor).rgb, 1.0);
            else if (mode == 4) gl_FragColor = hasPlate ? texture2D(plate, at) : vec4(.035,.05,.12,1.);
            else {
                vec4 result = effectColor();
                vec2 place = ((sensor - crop.xy) / crop.zw - .5) * vec2(2., -2.);
                if (mode != 6) result.rgb = grade(result.rgb, sensor, place, false);
                gl_FragColor = result;
            }
        }
        """;

    private final int program, texture, mode, progress, size, crop, hasPlate, phase;
    private static final int COLS = 144, ROWS = 84;
    private final FloatBuffer grid = ByteBuffer.allocateDirect(COLS * ROWS * 8)
            .order(ByteOrder.nativeOrder()).asFloatBuffer();
    private final FloatBuffer corners;
    private MotionWorker.Texture uploaded;
    private int style;
    private float position;

    MotionLayer(FloatBuffer corners, int rotation, boolean mirror, float aspect) throws IOException {
        this.corners = corners;
        program = glCreateProgram();
        int vert = Renderer.shader(GL_VERTEX_SHADER, VERTEX);
        int frag = Renderer.shader(GL_FRAGMENT_SHADER, FRAGMENT);
        glAttachShader(program, vert);
        glAttachShader(program, frag);
        glDeleteShader(vert);
        glDeleteShader(frag);
        glBindAttribLocation(program, 0, "vertex");
        glLinkProgram(program);
        int[] names = new int[1];
        glGetProgramiv(program, GL_LINK_STATUS, names, 0);
        if (names[0] == 0) {
            String error = glGetProgramInfoLog(program);
            glDeleteProgram(program);
            throw new IOException(error);
        }
        glUseProgram(program);
        float a = (float)Math.toRadians(rotation), c = Math.round(Math.cos(a)), s = Math.round(Math.sin(a));
        float m = mirror ? -1 : 1;
        glUniformMatrix2fv(location("toView"), 1, false, new float[]{m*c,s,-m*s,c}, 0);
        glUniformMatrix2fv(location("toSensor"), 1, false, new float[]{m*c,-m*s,s,c}, 0);
        glUniform1f(location("aspect"), aspect);
        glUniform1i(location("frame"), 0);
        glUniform1i(location("plate"), 1);
        mode = location("mode");
        crop = location("crop");
        progress = location("progress");
        size = location("pointSize");
        hasPlate = location("hasPlate");
        phase = location("phase");
        glGenTextures(1, names, 0);
        texture = names[0];
        glActiveTexture(GL_TEXTURE1);
        glBindTexture(GL_TEXTURE_2D, texture);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, 1, 1, 0, GL_RGBA, GL_UNSIGNED_BYTE, null);
        glActiveTexture(GL_TEXTURE0);
        for (int y = 0; y < ROWS; y++) for (int x = 0; x < COLS; x++)
            grid.put((x + .5f) / COLS).put((y + .5f) / ROWS);
        grid.flip();
    }

    private int location(String name) { return glGetUniformLocation(program, name); }

    void apply(Look look, android.util.Size size) { Renderer.applyLook(program, look, size); }

    void prepare(MotionWorker.Playback playback, long now, float x, float y, float w, float h,
                 boolean maskAvailable, float grainPhase) {
        glUseProgram(program);
        glUniform4f(crop, x, y, w, h);
        if (playback == null || playback.reaction.expired(now)) {
            style = 0;
            uploaded = null;
            return;
        }
        style = switch (playback.reaction.effect) {
            case PIXEL -> 2;
            case PORTAL -> 3;
            case GIF -> 4;
            case CONFETTI -> 6;
            default -> 1;
        };
        position = playback.reaction.position(now);
        glUniform1f(phase, grainPhase);
        MotionWorker.Texture image = maskAvailable || playback.gif != null ? playback.texture : null;
        if (image != null && image != uploaded) {
            glActiveTexture(GL_TEXTURE1);
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, image.width, image.height, 0,
                    GL_RGBA, GL_UNSIGNED_BYTE, image.pixels);
            glActiveTexture(GL_TEXTURE0);
        }
        uploaded = image;
    }

    void sample() {
        glUniform1i(mode, 0);
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    }

    void composite(int shortSide) {
        if (style == 0 || (position == 0 && style != 4)) return;
        glUseProgram(program);
        glEnable(GL_BLEND);
        glBlendFuncSeparate(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA, GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
        glUniform1f(progress, position);
        glUniform1i(hasPlate, uploaded == null ? 0 : 1);
        if (style != 6) {
            glUniform1i(mode, style);
            glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
        }
        if (style == 6 || (style == 1 && position > 0 && position < 1)) {
            glUniform1i(mode, style == 1 ? 5 : 6);
            glUniform1f(size, shortSide / 85f);
            glVertexAttribPointer(0, 2, GL_FLOAT, false, 0, grid);
            glDrawArrays(GL_POINTS, 0, style == 6 ? 204 : COLS * ROWS);
            glVertexAttribPointer(0, 2, GL_FLOAT, false, 0, corners);
        }
        glDisable(GL_BLEND);
    }

    void release() {
        glDeleteTextures(1, new int[]{texture}, 0);
        glDeleteProgram(program);
    }
}
