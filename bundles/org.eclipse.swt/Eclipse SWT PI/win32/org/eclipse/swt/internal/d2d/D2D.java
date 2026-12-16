/*******************************************************************************
 * Copyright (c) 2026 Eclipse Platform Contributors.
 *
 * This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package org.eclipse.swt.internal.d2d;

import java.util.*;

import org.eclipse.swt.internal.*;

/**
 * Experimental Direct2D / DirectWrite native bindings for Windows Canvas and GC rendering.
 * Controlled via system property {@code org.eclipse.swt.win32.d2d}:
 * <ul>
 *   <li>{@code off} (default) - standard GDI/GDI+ rendering</li>
 *   <li>{@code hwnd} - persistent GPU-backed {@code ID2D1HwndRenderTarget} (immediate present)</li>
 *   <li>{@code hwnd-vsync} - persistent GPU-backed {@code ID2D1HwndRenderTarget} (VSync present)</li>
 *   <li>{@code dc} - {@code ID2D1DCRenderTarget} bound to paint {@code HDC}</li>
 * </ul>
 */
public final class D2D {
	public static final int MODE_OFF = 0;
	public static final int MODE_HWND = 1;
	public static final int MODE_HWND_VSYNC = 2;
	public static final int MODE_DC = 3;

	public static final int D2DERR_RECREATE_TARGET = 0x8899000C;

	private static boolean loaded;
	private static boolean initialized;
	private static int mode = parseMode(System.getProperty("org.eclipse.swt.win32.d2d", "off"));

	/** Listeners notified before a Direct2D render target is destroyed (to release target-owned bitmaps). */
	private static final Map<Long, List<Runnable>> targetCleanupCallbacks = new HashMap<>();

	private D2D() {
	}

	private static int parseMode(String value) {
		if (value == null) return MODE_OFF;
		return switch (value.trim().toLowerCase(Locale.ROOT)) {
			case "hwnd", "true", "on" -> MODE_HWND;
			case "hwnd-vsync", "vsync" -> MODE_HWND_VSYNC;
			case "dc" -> MODE_DC;
			default -> MODE_OFF;
		};
	}

	public static int getMode() {
		return mode;
	}

	public static void setMode(int newMode) {
		mode = newMode;
	}

	public static boolean isEnabled() {
		return mode != MODE_OFF && ensureInitialized();
	}

	public static boolean ensureInitialized() {
		if (initialized) return true;
		if (!loaded) {
			try {
				Library.loadLibrary("swt-d2d"); //$NON-NLS-1$
				loaded = true;
			} catch (Throwable t) {
				return false;
			}
		}
		initialized = init();
		return initialized;
	}

	public static void registerTargetCleanup(long target, Runnable callback) {
		targetCleanupCallbacks.computeIfAbsent(target, _ -> new ArrayList<>()).add(callback);
	}

	public static void destroyTargetWithCallbacks(long target) {
		if (target == 0) return;
		List<Runnable> callbacks = targetCleanupCallbacks.remove(target);
		if (callbacks != null) {
			for (Runnable r : callbacks) {
				r.run();
			}
		}
		destroyTarget(target);
	}

	public static final native boolean init();
	public static final native void shutdown();
	public static final native String getAdapterInfo();

	public static final native long createHwndTarget(long hwnd, int width, int height, boolean vsync);
	public static final native boolean resizeHwndTarget(long target, int width, int height);
	public static final native long createDcTarget();
	public static final native boolean beginDcPaint(long hdc, int left, int top, int width, int height);
	public static final native int endDcPaint();
	public static final native boolean beginHwndPaint(long target, long hdc, int clientW, int clientH, int psLeft, int psTop, int psW, int psH);
	public static final native int endHwndPaint(long target);
	public static final native void destroyTarget(long target);

	public static final native void clear(long target, int colorRef);

	public static final native void setAntialias(long target, boolean antialias);
	public static final native void setTransform(long target, float m11, float m12, float m21, float m22, float dx, float dy);
	public static final native void pushClip(long target, float left, float top, float right, float bottom);
	public static final native void popClip(long target);

	public static final native void fillRectangle(long target, float x, float y, float w, float h, int colorRef, float alpha);
	public static final native void drawRectangle(long target, float x, float y, float w, float h, int colorRef, float alpha, float strokeWidth);
	public static final native void fillRoundRectangle(long target, float x, float y, float w, float h, float rx, float ry, int colorRef, float alpha);
	public static final native void drawRoundRectangle(long target, float x, float y, float w, float h, float rx, float ry, int colorRef, float alpha, float strokeWidth);
	public static final native void fillEllipse(long target, float cx, float cy, float rx, float ry, int colorRef, float alpha);
	public static final native void drawEllipse(long target, float cx, float cy, float rx, float ry, int colorRef, float alpha, float strokeWidth);
	public static final native void drawLine(long target, float x1, float y1, float x2, float y2, int colorRef, float alpha, float strokeWidth);
	public static final native void drawPolyline(long target, int[] points, int count, int colorRef, float alpha, float strokeWidth, boolean closed);
	public static final native void fillPolygon(long target, int[] points, int count, int colorRef, float alpha, boolean winding);
	public static final native void fillGradientRectangle(long target, float x, float y, float w, float h, int startColorRef, int endColorRef, float alpha, boolean vertical);

	public static final native long createBitmapFromHBitmap(long target, long hBitmap, int transparentPixel);
	public static final native void destroyBitmap(long bitmap);
	public static final native void drawBitmap(long target, long bitmap, float dstX, float dstY, float dstW, float dstH, float srcX, float srcY, float srcW, float srcH, float alpha, boolean linear);

	public static final native void drawText(long target, String text, long hFont, float x, float y, int colorRef, float alpha);
}
