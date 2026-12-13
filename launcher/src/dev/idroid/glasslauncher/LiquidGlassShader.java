// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.glasslauncher;

import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.os.Build;
import android.view.View;

/**
 * Real-time GPU Liquid Glass optical shader using Android AGSL ({@link RuntimeShader}, API 33+).
 * Computes analytical continuous rounded-rect SDF normals per pixel, bends wallpaper rays along
 * the curved glass dome bevel (Snell-style refraction), applies subtle RGB chromatic dispersion
 * at the curved bezel, blends sharp rim magnification with frosted interior blur, and renders
 * tilt-reactive Fresnel specular rim highlights at 120 Hz.
 */
final class LiquidGlassShader {
    /** Global normalized specular light direction driven by TiltSensor (defaults top-left). */
    private static volatile float lightX = -0.32f;
    private static volatile float lightY = -0.95f;
    /** Global wallpaper parallax offset in screen pixels so refracted glass stays locked to backdrop. */
    private static volatile float parallaxX = 0f;
    private static volatile float parallaxY = 0f;
    /** Matches the wallpaper ImageView scale (1.07x) so refracted backdrop aligns pixel-for-pixel. */
    private static volatile float wallpaperScale = 1.07f;
    private static volatile boolean agslBroken = false;

    private static final String AGSL_GLASS =
            "uniform shader uBlur;\n"
          + "uniform shader uSharp;\n"
          + "uniform float2 uSize;\n"
          + "uniform float2 uOrigin;\n"
          + "uniform float2 uScreen;\n"
          + "uniform float2 uBlurSize;\n"
          + "uniform float2 uSharpSize;\n"
          + "uniform float2 uParallax;\n"
          + "uniform float2 uLight;\n"
          + "uniform float uWpScale;\n"
          + "uniform float uRadius;\n"
          + "uniform float uRefract;\n"
          + "uniform float uDispersion;\n"
          + "uniform float uBlurMix;\n"
          + "uniform float uRimBoost;\n"
          + "uniform float4 uTintTop;\n"
          + "uniform float4 uTintBot;\n"
          + "\n"
          + "float sdRoundBox(float2 p, float2 b, float r) {\n"
          + "    float2 q = abs(p) - b + float2(r);\n"
          + "    return length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - r;\n"
          + "}\n"
          + "\n"
          + "half3 sampleBackdrop(float2 screenPt, float blurFactor) {\n"
          + "    float2 center = uScreen * 0.5;\n"
          + "    float2 bmPt = (screenPt - uParallax - center) / max(uWpScale, 0.5) + center;\n"
          + "    float2 uv = clamp(bmPt / max(uScreen, float2(1.0)), float2(0.002), float2(0.998));\n"
          + "    half3 sCol = uSharp.eval(uv * uSharpSize).rgb;\n"
          + "    half3 bCol = uBlur.eval(uv * uBlurSize).rgb;\n"
          + "    return mix(sCol, bCol, half(blurFactor));\n"
          + "}\n"
          + "\n"
          + "half4 main(float2 fragCoord) {\n"
          + "    float2 halfSize = uSize * 0.5;\n"
          + "    float r = min(uRadius, min(halfSize.x, halfSize.y));\n"
          + "    float2 p = fragCoord - halfSize;\n"
          + "    float d = sdRoundBox(p, halfSize, r);\n"
          + "    float aa = 1.0 - smoothstep(-0.85, 0.85, d);\n"
          + "    if (aa <= 0.001) return half4(0.0);\n"
          + "\n"
          + "    // Smooth analytical outward surface normal via centered finite differences.\n"
          + "    float eps = 0.75;\n"
          + "    float dx = sdRoundBox(p + float2(eps, 0.0), halfSize, r) - sdRoundBox(p - float2(eps, 0.0), halfSize, r);\n"
          + "    float dy = sdRoundBox(p + float2(0.0, eps), halfSize, r) - sdRoundBox(p - float2(0.0, eps), halfSize, r);\n"
          + "    float2 n = float2(dx, dy);\n"
          + "    float nLen = length(n);\n"
          + "    n = (nLen > 0.0001) ? (n / nLen) : float2(0.0, -1.0);\n"
          + "\n"
          + "    float edgeDist = max(0.0, -d);\n"
          + "    float bevel = clamp(min(r * 0.92, min(uSize.x, uSize.y) * 0.44), 10.0, 42.0);\n"
          + "    float t = clamp(1.0 - edgeDist / bevel, 0.0, 1.0);\n"
          + "    // Polynomial curve (~t^2.35): strictly NaN-proof on Mali GPUs (no pow(0, y)).\n"
          + "    float t2 = t * t;\n"
          + "    float domeSlope = t2 * (0.45 + 0.55 * t);\n"
          + "\n"
          + "    // Optical refraction bends rays inward near the curved glass bevel + RGB dispersion.\n"
          + "    float2 screenBase = uOrigin + fragCoord;\n"
          + "    float2 refractOff = -n * (domeSlope * uRefract);\n"
          + "    float2 dispOff = n * (domeSlope * uDispersion);\n"
          + "    // Beveled rim looks slightly clearer (lens magnification) than the frosted interior.\n"
          + "    float localBlur = clamp(uBlurMix * (1.0 - domeSlope * 0.58), 0.06, 1.0);\n"
          + "\n"
          + "    half rCh = sampleBackdrop(screenBase + refractOff - dispOff, localBlur).r;\n"
          + "    half gCh = sampleBackdrop(screenBase + refractOff, localBlur).g;\n"
          + "    half bCh = sampleBackdrop(screenBase + refractOff + dispOff, localBlur).b;\n"
          + "    half3 bg = half3(rCh, gCh, bCh);\n"
          + "\n"
          + "    // Gentle vibrancy boost so silk waves remain luminous through the lens.\n"
          + "    half luma = dot(bg, half3(0.299, 0.587, 0.114));\n"
          + "    bg = clamp(mix(half3(luma), bg, half(1.22)) + half3(0.028), half3(0.0), half3(1.0));\n"
          + "\n"
          + "    // Vertical translucent tint + subtle internal caustic glow.\n"
          + "    float vy = clamp(fragCoord.y / max(uSize.y, 1.0), 0.0, 1.0);\n"
          + "    half4 tint = half4(mix(uTintTop, uTintBot, vy));\n"
          + "    half3 col = mix(bg, tint.rgb, tint.a);\n"
          + "\n"
          + "    // Glossy top internal lens sheen + subtle inner caustic bounce near rim.\n"
          + "    float topSheen = (1.0 - smoothstep(0.0, 0.52, vy)) * 0.085;\n"
          + "    float innerCaustic = (t2 * t) * 0.15 * uRimBoost;\n"
          + "    col += half3(topSheen + innerCaustic);\n"
          + "\n"
          + "    // Crisp tilt-reactive Fresnel specular rim highlight (top-left primary + bottom-right bounce).\n"
          + "    float rimLine = 1.0 - smoothstep(0.35, 2.6, edgeDist);\n"
          + "    float s1 = max(0.0, dot(n, uLight));\n"
          + "    float s2 = max(0.0, dot(n, -uLight));\n"
          + "    float spec1 = s1 * s1 * (0.4 + 0.6 * s1);\n"
          + "    float spec2 = s2 * s2 * s2 * 0.68;\n"
          + "    float rimSpec = rimLine * (0.24 + spec1 * 0.90 + spec2) * uRimBoost;\n"
          + "    // Delicate dark micro-inset right inside the bright rim for physical glass thickness.\n"
          + "    float innerEdgeShadow = smoothstep(0.0, 2.2, edgeDist) * (1.0 - smoothstep(2.2, 5.5, edgeDist)) * 0.065;\n"
          + "    col = clamp(col + half3(rimSpec) - half3(innerEdgeShadow), half3(0.0), half3(1.0));\n"
          + "\n"
          + "    return half4(col * half(aa), half(aa));\n"
          + "}\n";

    private LiquidGlassShader() { }

    static boolean isSupported() {
        return Build.VERSION.SDK_INT >= 33 && !agslBroken;
    }

    static void setLightDirection(float lx, float ly) {
        lightX = lx;
        lightY = ly;
    }

    static void setParallax(float px, float py) {
        parallaxX = px;
        parallaxY = py;
    }

    static void setWallpaperScale(float scale) {
        wallpaperScale = scale;
    }

    static float lightX() { return lightX; }
    static float lightY() { return lightY; }
    static float parallaxX() { return parallaxX; }
    static float parallaxY() { return parallaxY; }

    /** Per-drawable GPU shader holder caching compiled RuntimeShader and BitmapShaders. */
    static final class Instance {
        private RuntimeShader shader;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private Bitmap boundSharp;
        private Bitmap boundBlur;
        private final int[] loc = new int[2];

        Instance() {
            if (isSupported()) {
                try {
                    shader = new RuntimeShader(AGSL_GLASS);
                    paint.setShader(shader);
                } catch (RuntimeException e) {
                    agslBroken = true;
                    shader = null;
                }
            }
        }

        boolean draw(Canvas canvas, View host, float width, float height, float screenW, float screenH,
                     float radius, float refractPx, float dispersionPx, float blurMix, float rimBoost,
                     int tintTopArgb, int tintBotArgb, boolean useHeavyBlur) {
            if (shader == null || host == null || width <= 1f || height <= 1f) return false;
            Bitmap sharp = LiquidWallpaper.sharp();
            Bitmap blur = useHeavyBlur ? LiquidWallpaper.heavyBlurred() : LiquidWallpaper.blurred();
            if (sharp == null || sharp.isRecycled() || blur == null || blur.isRecycled()) return false;

            try {
                if (boundSharp != sharp) {
                    boundSharp = sharp;
                    shader.setInputShader("uSharp",
                            new BitmapShader(sharp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
                }
                if (boundBlur != blur) {
                    boundBlur = blur;
                    shader.setInputShader("uBlur",
                            new BitmapShader(blur, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
                }
                host.getLocationInWindow(loc);
                shader.setFloatUniform("uSize", width, height);
                shader.setFloatUniform("uOrigin", loc[0], loc[1]);
                shader.setFloatUniform("uScreen", screenW, screenH);
                shader.setFloatUniform("uBlurSize", blur.getWidth(), blur.getHeight());
                shader.setFloatUniform("uSharpSize", sharp.getWidth(), sharp.getHeight());
                shader.setFloatUniform("uParallax", parallaxX, parallaxY);
                shader.setFloatUniform("uLight", lightX, lightY);
                shader.setFloatUniform("uWpScale", wallpaperScale);
                shader.setFloatUniform("uRadius", radius);
                shader.setFloatUniform("uRefract", refractPx);
                shader.setFloatUniform("uDispersion", dispersionPx);
                shader.setFloatUniform("uBlurMix", blurMix);
                shader.setFloatUniform("uRimBoost", rimBoost);
                shader.setFloatUniform("uTintTop",
                        ((tintTopArgb >> 16) & 0xFF) / 255f,
                        ((tintTopArgb >> 8) & 0xFF) / 255f,
                        (tintTopArgb & 0xFF) / 255f,
                        ((tintTopArgb >>> 24) & 0xFF) / 255f);
                shader.setFloatUniform("uTintBot",
                        ((tintBotArgb >> 16) & 0xFF) / 255f,
                        ((tintBotArgb >> 8) & 0xFF) / 255f,
                        (tintBotArgb & 0xFF) / 255f,
                        ((tintBotArgb >>> 24) & 0xFF) / 255f);
                canvas.drawRect(0f, 0f, width, height, paint);
                return true;
            } catch (RuntimeException e) {
                agslBroken = true;
                shader = null;
                return false;
            }
        }
    }
}
