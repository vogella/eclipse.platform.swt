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
package org.eclipse.swt.tests.win32.snippets;

import java.util.*;

import org.eclipse.swt.*;
import org.eclipse.swt.graphics.*;
import org.eclipse.swt.internal.d2d.*;
import org.eclipse.swt.layout.*;
import org.eclipse.swt.widgets.*;

/**
 * Benchmarks SWT Win32 Canvas/GC rendering across:
 * <ul>
 *   <li>Plain GDI (non-advanced GC)</li>
 *   <li>GDI+ (SWT advanced GC)</li>
 *   <li>Direct2D ID2D1DCRenderTarget (BindDC + BeginBufferedPaint)</li>
 *   <li>Direct2D ID2D1HwndRenderTarget (persistent GPU surface, immediate present)</li>
 * </ul>
 */
public class Direct2DBenchmark {

	private static final int CANVAS_W = 800;
	private static final int CANVAS_H = 600;
	private static final int WARMUP_FRAMES = 15;
	private static final int MEASURE_FRAMES = 60;

	record Stats(double medianMs, double meanMs, double p95Ms, double fps) {}

	@FunctionalInterface
	interface FramePainter {
		void paint(GC gc, int frame);
	}

	public static void main(String[] args) {
		Display display = new Display();
		try {
			D2D.ensureInitialized();
			System.out.println("=== SWT Win32 GDI/GDI+ vs Direct2D Benchmark ===");
			System.out.println("Java:    " + System.getProperty("java.version") + " (" + System.getProperty("java.vm.name") + ")");
			System.out.println("OS:      " + System.getProperty("os.name") + " " + System.getProperty("os.version"));
			System.out.println("DPI:     " + display.getDPI());
			System.out.println("Adapter: " + D2D.getAdapterInfo());
			System.out.println("Canvas:  " + CANVAS_W + "x" + CANVAS_H + ", warmup=" + WARMUP_FRAMES + ", measured=" + MEASURE_FRAMES);
			System.out.println();

			// Shared test resources
			Color bgDark = new Color(30, 32, 36);
			Color[] palette = new Color[] {
				new Color(66, 133, 244),
				new Color(234, 67, 53),
				new Color(251, 188, 4),
				new Color(52, 168, 83),
				new Color(171, 71, 188),
				new Color(0, 172, 193)
			};
			Color borderColor = new Color(210, 215, 224);
			Color textColor = new Color(235, 238, 244);
			Font font = new Font(display, "Segoe UI", 10, SWT.NORMAL);

			// Create 8 distinct 64x64 32-bit RGBA icons (simulating toolbar/diagram PNGs)
			Image[] alphaImages = new Image[8];
			for (int k = 0; k < alphaImages.length; k++) {
				alphaImages[k] = createAlphaTestImage(display, 64, 64, k);
			}

			try {
				// 1. Vector Diagram (GEF/Draw2D-like)
				FramePainter vectorDiagram = (gc, frame) -> {
					gc.setAntialias(SWT.ON);
					gc.setBackground(bgDark);
					gc.fillRectangle(0, 0, CANVAS_W, CANVAS_H);
					int shift = (frame * 3) % 40;
					// 250 antialiased connecting lines
					gc.setLineWidth(2);
					gc.setAlpha(180);
					for (int i = 0; i < 250; i++) {
						gc.setForeground(palette[i % palette.length]);
						int x1 = (i * 37 + shift) % CANVAS_W;
						int y1 = (i * 23) % CANVAS_H;
						int x2 = (i * 53 + 120) % CANVAS_W;
						int y2 = (i * 41 + 80) % CANVAS_H;
						gc.drawLine(x1, y1, x2, y2);
					}
					// 250 rounded-rect nodes + borders
					gc.setLineWidth(1);
					for (int i = 0; i < 250; i++) {
						int x = (i * 47 + shift) % (CANVAS_W - 70);
						int y = (i * 31) % (CANVAS_H - 34);
						gc.setAlpha(210);
						gc.setBackground(palette[i % palette.length]);
						gc.fillRoundRectangle(x, y, 64, 28, 10, 10);
						gc.setAlpha(255);
						gc.setForeground(borderColor);
						gc.drawRoundRectangle(x, y, 64, 28, 10, 10);
					}
					// 100 translucent circles
					gc.setAlpha(120);
					for (int i = 0; i < 100; i++) {
						gc.setBackground(palette[(i + 2) % palette.length]);
						int x = (i * 73 + shift) % (CANVAS_W - 36);
						int y = (i * 59) % (CANVAS_H - 36);
						gc.fillOval(x, y, 32, 32);
					}
				};
				runComparison(display, "1. Vector Diagram (250 AA lines + 250 roundRects + 100 alpha ovals)", vectorDiagram, false);

				// 2. Scaled + Alpha Images (Icon/Tile Grid)
				FramePainter scaledImages = (gc, frame) -> {
					gc.setAntialias(SWT.ON);
					gc.setBackground(bgDark);
					gc.fillRectangle(0, 0, CANVAS_W, CANVAS_H);
					gc.setAlpha(200);
					int shift = (frame * 2) % 32;
					for (int i = 0; i < 400; i++) {
						Image img = alphaImages[i % alphaImages.length];
						int col = i % 20;
						int row = i / 20;
						int dx = col * 38 + (shift % 16);
						int dy = row * 28;
						gc.drawImage(img, 0, 0, 64, 64, dx, dy, 48, 48);
					}
				};
				runComparison(display, "2. Scaled Alpha Images (400x 64->48px 32-bit RGBA drawImage)", scaledImages, false);

				// 3. Rounded Chrome & Gradients (CTabFolder / Modern UI Cards)
				FramePainter chromeGradients = (gc, frame) -> {
					gc.setAntialias(SWT.ON);
					gc.setBackground(bgDark);
					gc.fillRectangle(0, 0, CANVAS_W, CANVAS_H);
					int shift = (frame * 2) % 24;
					for (int i = 0; i < 100; i++) {
						int x = (i % 10) * 78 + 8;
						int y = (i / 10) * 58 + 8;
						gc.setAlpha(220);
						gc.setForeground(palette[i % palette.length]);
						gc.setBackground(palette[(i + 1) % palette.length]);
						gc.fillGradientRectangle(x, y, 70, 48, (i & 1) == 0);
					}
					gc.setAlpha(200);
					for (int i = 0; i < 300; i++) {
						int x = (i * 29 + shift) % (CANVAS_W - 90);
						int y = (i * 19) % (CANVAS_H - 30);
						gc.setBackground(palette[i % palette.length]);
						gc.fillRoundRectangle(x, y, 84, 24, 12, 12);
						gc.setForeground(borderColor);
						gc.drawRoundRectangle(x, y, 84, 24, 12, 12);
					}
				};
				runComparison(display, "3. Rounded Chrome & Gradients (100 gradients + 300 roundRects)", chromeGradients, false);

				// 4. Text Rendering (Advanced GC: GDI+ vs DirectWrite vs Plain GDI)
				FramePainter advancedText = (gc, frame) -> {
					gc.setAdvanced(true);
					gc.setAntialias(SWT.ON);
					gc.setBackground(bgDark);
					gc.fillRectangle(0, 0, CANVAS_W, CANVAS_H);
					gc.setFont(font);
					gc.setForeground(textColor);
					gc.setAlpha(235);
					int shift = frame % 10;
					for (int i = 0; i < 400; i++) {
						int col = i % 8;
						int row = i / 8;
						gc.drawString("Node_" + i + " (" + shift + ")", col * 98 + 4, row * 12, true);
					}
				};
				runComparison(display, "4a. Advanced Text (400 drawString calls with alpha)", advancedText, false);

				FramePainter plainText = (gc, frame) -> {
					gc.setBackground(bgDark);
					gc.fillRectangle(0, 0, CANVAS_W, CANVAS_H);
					gc.setFont(font);
					gc.setForeground(textColor);
					int shift = frame % 10;
					for (int i = 0; i < 400; i++) {
						int col = i % 8;
						int row = i / 8;
						gc.drawString("Node_" + i + " (" + shift + ")", col * 98 + 4, row * 12, true);
					}
				};
				runComparison(display, "4b. Plain Text (400 drawString calls, no alpha)", plainText, true);

				// 5. Simple Opaque Primitives (Plain GDI stronghold!)
				FramePainter simpleOpaque = (gc, frame) -> {
					gc.setBackground(bgDark);
					gc.fillRectangle(0, 0, CANVAS_W, CANVAS_H);
					int shift = frame % 20;
					for (int i = 0; i < 500; i++) {
						gc.setBackground(palette[i % palette.length]);
						int x = (i * 41 + shift) % (CANVAS_W - 40);
						int y = (i * 29) % (CANVAS_H - 20);
						gc.fillRectangle(x, y, 36, 16);
					}
					for (int i = 0; i < 500; i++) {
						gc.setForeground(palette[(i + 3) % palette.length]);
						int x1 = (i * 31 + shift) % CANVAS_W;
						int y1 = (i * 17) % CANVAS_H;
						gc.drawLine(x1, y1, (x1 + 90) % CANVAS_W, (y1 + 40) % CANVAS_H);
					}
				};
				runComparison(display, "5. Simple Opaque Primitives (500 fillRect + 500 drawLine, NO AA/alpha)", simpleOpaque, true);

				// 6. Multi-Canvas Resize Stress (25 child Canvases resizing 40x)
				runResizeComparison(display, bgDark, palette);

				// 7. Visual correctness sanity check (capture rendered Canvas pixels via screen copyArea)
				verifyRenderedOutput(display, vectorDiagram, scaledImages, chromeGradients);

			} finally {
				for (Image img : alphaImages) {
					img.dispose();
				}
				font.dispose();
			}
		} finally {
			D2D.shutdown();
			display.dispose();
		}
	}

	private static void runComparison(Display display, String title, FramePainter painter, boolean includePlainGdi) {
		System.out.println("--- " + title + " ---");
		Stats gdiStats = null;
		if (includePlainGdi) {
			D2D.setMode(D2D.MODE_OFF);
			gdiStats = benchmarkCanvas(display, painter, false);
		}
		D2D.setMode(D2D.MODE_OFF);
		Stats gdipStats = benchmarkCanvas(display, painter, true);

		D2D.setMode(D2D.MODE_DC);
		Stats d2dDcStats = benchmarkCanvas(display, painter, false);

		D2D.setMode(D2D.MODE_HWND);
		Stats d2dHwndStats = benchmarkCanvas(display, painter, false);

		D2D.setMode(D2D.MODE_OFF);

		System.out.printf("  %-26s | %8s | %8s | %8s | %7s | %s%n",
			"Backend", "Median", "Mean", "P95", "FPS", "vs GDI+");
		System.out.println("  ---------------------------+----------+----------+----------+---------+---------");
		if (gdiStats != null) {
			printRow("Plain GDI (non-advanced)", gdiStats, gdipStats.medianMs());
		}
		printRow("GDI+ (current SWT)", gdipStats, gdipStats.medianMs());
		printRow("Direct2D (DC / BindDC)", d2dDcStats, gdipStats.medianMs());
		printRow("Direct2D (HWND GPU)", d2dHwndStats, gdipStats.medianMs());
		System.out.println();
	}

	private static void printRow(String label, Stats s, double baselineMedianMs) {
		double speedup = baselineMedianMs / s.medianMs();
		System.out.printf("  %-26s | %6.2fms | %6.2fms | %6.2fms | %7.1f | %5.2fx%n",
			label, s.medianMs(), s.meanMs(), s.p95Ms(), s.fps(), speedup);
	}

	private static Stats benchmarkCanvas(Display display, FramePainter painter, boolean forceGdip) {
		Shell shell = new Shell(display, SWT.SHELL_TRIM);
		shell.setLayout(new FillLayout());
		shell.setSize(CANVAS_W + 40, CANVAS_H + 60);
		Canvas canvas = new Canvas(shell, SWT.DOUBLE_BUFFERED | SWT.NO_BACKGROUND);
		int[] frameCounter = { 0 };
		canvas.addPaintListener(e -> {
			if (forceGdip) {
				e.gc.setAdvanced(true);
			}
			painter.paint(e.gc, frameCounter[0]);
		});
		shell.open();
		while (display.readAndDispatch()) {
			// flush initial open/layout events
		}

		// Warmup
		for (int i = 0; i < WARMUP_FRAMES; i++) {
			frameCounter[0] = i;
			canvas.redraw();
			canvas.update();
		}

		// Measure
		double[] samplesMs = new double[MEASURE_FRAMES];
		for (int i = 0; i < MEASURE_FRAMES; i++) {
			frameCounter[0] = WARMUP_FRAMES + i;
			long t0 = System.nanoTime();
			canvas.redraw();
			canvas.update();
			long t1 = System.nanoTime();
			samplesMs[i] = (t1 - t0) / 1_000_000.0;
		}

		shell.dispose();
		while (display.readAndDispatch()) {
			// flush dispose
		}
		return summarize(samplesMs);
	}

	private static void runResizeComparison(Display display, Color bgDark, Color[] palette) {
		System.out.println("--- 6. Multi-Canvas Resize Stress (25 child Canvases x 40 resizes) ---");
		int[] modes = { D2D.MODE_OFF, D2D.MODE_DC, D2D.MODE_HWND };
		String[] names = { "GDI+ (25 Canvases)", "Direct2D DC (25 Canvases)", "Direct2D HWND GPU (25)" };
		double baseline = 0;

		System.out.printf("  %-26s | %8s | %8s | %8s | %7s | %s%n",
			"Backend", "Median", "Mean", "P95", "FPS", "vs GDI+");
		System.out.println("  ---------------------------+----------+----------+----------+---------+---------");
		for (int m = 0; m < modes.length; m++) {
			D2D.setMode(modes[m]);
			Shell shell = new Shell(display, SWT.SHELL_TRIM);
			shell.setLayout(new GridLayout(5, true));
			shell.setSize(650, 500);
			Canvas[] canvases = new Canvas[25];
			for (int i = 0; i < canvases.length; i++) {
				final int idx = i;
				Canvas c = new Canvas(shell, SWT.DOUBLE_BUFFERED | SWT.NO_BACKGROUND);
				c.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
				c.addPaintListener(e -> {
					Point sz = c.getSize();
					e.gc.setAntialias(SWT.ON);
					e.gc.setBackground(bgDark);
					e.gc.fillRectangle(0, 0, sz.x, sz.y);
					e.gc.setBackground(palette[idx % palette.length]);
					e.gc.fillRoundRectangle(4, 4, Math.max(4, sz.x - 8), Math.max(4, sz.y - 8), 8, 8);
				});
				canvases[i] = c;
			}
			shell.open();
			while (display.readAndDispatch()) {}

			// Warmup
			for (int i = 0; i < 6; i++) {
				shell.setSize(650 + (i % 2) * 200, 500 + (i % 2) * 150);
				shell.update();
				while (display.readAndDispatch()) {}
			}

			double[] samples = new double[40];
			for (int i = 0; i < samples.length; i++) {
				int w = 600 + (i % 8) * 50;
				int h = 450 + (i % 8) * 35;
				long t0 = System.nanoTime();
				shell.setSize(w, h);
				shell.layout(true, true);
				for (Canvas c : canvases) {
					c.redraw();
					c.update();
				}
				long t1 = System.nanoTime();
				samples[i] = (t1 - t0) / 1_000_000.0;
			}
			shell.dispose();
			while (display.readAndDispatch()) {}
			Stats s = summarize(samples);
			if (m == 0) baseline = s.medianMs();
			printRow(names[m], s, baseline);
		}
		D2D.setMode(D2D.MODE_OFF);
		System.out.println();
	}

	private static void verifyRenderedOutput(Display display, FramePainter vectorDiagram, FramePainter scaledImages, FramePainter chromeGradients) {
		System.out.println("--- 7. Visual Output Verification (Rendered Pixel Check) ---");
		String[] names = { "VectorDiagram", "ScaledImages", "ChromeGradients" };
		FramePainter[] painters = { vectorDiagram, scaledImages, chromeGradients };
		for (int i = 0; i < painters.length; i++) {
			ImageData gdipImg = captureCanvas(display, painters[i], D2D.MODE_OFF);
			ImageData d2dDcImg = captureCanvas(display, painters[i], D2D.MODE_DC);
			ImageData d2dHwndImg = captureCanvas(display, painters[i], D2D.MODE_HWND);
			double diffDc = meanChannelDiff(gdipImg, d2dDcImg);
			double diffHwnd = meanChannelDiff(gdipImg, d2dHwndImg);
			int nonBgHwnd = countNonBackgroundPixels(d2dHwndImg, 30, 32, 36);
			System.out.printf("  %-16s | nonBgPixels=%d/%d | meanRGBDiff(GDI+ vs D2D-DC)=%.2f | meanRGBDiff(GDI+ vs D2D-HWND)=%.2f%n",
				names[i], nonBgHwnd, d2dHwndImg.width * d2dHwndImg.height, diffDc, diffHwnd);
		}
		D2D.setMode(D2D.MODE_OFF);
		System.out.println();
	}

	private static ImageData captureCanvas(Display display, FramePainter painter, int d2dMode) {
		D2D.setMode(d2dMode);
		Shell shell = new Shell(display, SWT.ON_TOP | SWT.NO_TRIM);
		shell.setLayout(new FillLayout());
		shell.setBounds(50, 50, CANVAS_W, CANVAS_H);
		Canvas canvas = new Canvas(shell, SWT.DOUBLE_BUFFERED | SWT.NO_BACKGROUND);
		canvas.addPaintListener(e -> painter.paint(e.gc, 0));
		shell.open();
		while (display.readAndDispatch()) {}
		canvas.redraw();
		canvas.update();
		while (display.readAndDispatch()) {}
		Point pt = canvas.toDisplay(0, 0);
		Image shot = new Image(display, CANVAS_W, CANVAS_H);
		GC screenGc = new GC(display);
		screenGc.copyArea(shot, pt.x, pt.y);
		screenGc.dispose();
		ImageData data = shot.getImageData();
		shot.dispose();
		shell.dispose();
		while (display.readAndDispatch()) {}
		return data;
	}

	private static double meanChannelDiff(ImageData a, ImageData b) {
		int w = Math.min(a.width, b.width);
		int h = Math.min(a.height, b.height);
		long totalDiff = 0;
		for (int y = 0; y < h; y += 2) {
			for (int x = 0; x < w; x += 2) {
				RGB ra = a.palette.getRGB(a.getPixel(x, y));
				RGB rb = b.palette.getRGB(b.getPixel(x, y));
				totalDiff += Math.abs(ra.red - rb.red) + Math.abs(ra.green - rb.green) + Math.abs(ra.blue - rb.blue);
			}
		}
		long samples = (long) ((w + 1) / 2) * ((h + 1) / 2) * 3;
		return samples > 0 ? (double) totalDiff / samples : 0;
	}

	private static int countNonBackgroundPixels(ImageData img, int bgR, int bgG, int bgB) {
		int count = 0;
		for (int y = 0; y < img.height; y++) {
			for (int x = 0; x < img.width; x++) {
				RGB rgb = img.palette.getRGB(img.getPixel(x, y));
				if (Math.abs(rgb.red - bgR) > 3 || Math.abs(rgb.green - bgG) > 3 || Math.abs(rgb.blue - bgB) > 3) {
					count++;
				}
			}
		}
		return count;
	}

	private static Stats summarize(double[] samples) {
		double[] sorted = Arrays.copyOf(samples, samples.length);
		Arrays.sort(sorted);
		double sum = 0;
		for (double v : sorted) sum += v;
		double mean = sum / sorted.length;
		double median = sorted[sorted.length / 2];
		double p95 = sorted[(int) Math.min(sorted.length - 1, Math.floor(sorted.length * 0.95))];
		double fps = median > 0 ? 1000.0 / median : 0;
		return new Stats(median, mean, p95, fps);
	}

	private static Image createAlphaTestImage(Display display, int w, int h, int variant) {
		PaletteData palette = new PaletteData(0xFF0000, 0xFF00, 0xFF);
		ImageData data = new ImageData(w, h, 24, palette);
		byte[] alphaData = new byte[w * h];
		int cx = w / 2, cy = h / 2;
		int rMax = Math.min(cx, cy) - 2;
		for (int y = 0; y < h; y++) {
			for (int x = 0; x < w; x++) {
				int dx = x - cx, dy = y - cy;
				double dist = Math.sqrt(dx * dx + dy * dy);
				int r = (variant * 53 + x * 3) & 0xFF;
				int g = (variant * 97 + y * 3) & 0xFF;
				int b = ((variant + 3) * 71 + (x + y) * 2) & 0xFF;
				data.setPixel(x, y, (r << 16) | (g << 8) | b);
				int alpha = dist <= rMax ? (int) (255 * (1.0 - 0.4 * (dist / rMax))) : 0;
				alphaData[y * w + x] = (byte) Math.max(0, Math.min(255, alpha));
			}
		}
		data.alphaData = alphaData;
		return new Image(display, data);
	}
}
