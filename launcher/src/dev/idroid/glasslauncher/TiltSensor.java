// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.glasslauncher;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;

/**
 * Low-power tilt/gravity sensor feeding smoothed specular light direction and subtle 3D
 * wallpaper parallax into {@link LiquidGlassShader}. Only active while the launcher is in the
 * foreground, and only notifies listeners when tilt changes meaningfully so idle power is zero.
 */
final class TiltSensor implements SensorEventListener {
    interface Listener {
        void onTiltChanged(float tiltX, float tiltY, float lightX, float lightY);
    }

    private final SensorManager manager;
    private final Sensor sensor;
    private final Listener listener;
    private boolean registered;
    private float smoothX, smoothY;
    private float lastEmittedX, lastEmittedY;

    TiltSensor(Context c, Listener listener) {
        this.manager = c.getSystemService(SensorManager.class);
        Sensor s = manager != null ? manager.getDefaultSensor(Sensor.TYPE_GRAVITY) : null;
        if (s == null && manager != null) s = manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        this.sensor = s;
        this.listener = listener;
    }

    void start() {
        if (registered || manager == null || sensor == null) return;
        registered = manager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_UI);
    }

    void stop() {
        if (!registered || manager == null) return;
        registered = false;
        manager.unregisterListener(this);
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        if (event.values == null || event.values.length < 2) return;
        // Normalize gravity vector (~9.8 m/s^2) into [-1, 1] range.
        float gx = Math.max(-1f, Math.min(1f, event.values[0] / 9.81f));
        float gy = Math.max(-1f, Math.min(1f, (event.values[1] - 5.2f) / 9.81f));
        // Exponential smoothing for silky jitter-free motion.
        smoothX += (gx - smoothX) * 0.14f;
        smoothY += (gy - smoothY) * 0.14f;

        if (Math.abs(smoothX - lastEmittedX) < 0.006f && Math.abs(smoothY - lastEmittedY) < 0.006f) {
            return;
        }
        lastEmittedX = smoothX;
        lastEmittedY = smoothY;

        // Convert tilt into a subtle shifting top-left specular light vector.
        float lx = -0.32f - smoothX * 0.65f;
        float ly = -0.92f + smoothY * 0.45f;
        float len = (float) Math.hypot(lx, ly);
        if (len > 0.001f) { lx /= len; ly /= len; }
        listener.onTiltChanged(smoothX, smoothY, lx, ly);
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) { }
}
