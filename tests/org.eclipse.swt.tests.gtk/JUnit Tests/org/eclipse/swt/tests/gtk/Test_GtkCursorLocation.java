/*******************************************************************************
 * Copyright (c) 2026 vogella GmbH and others.
 *
 * This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package org.eclipse.swt.tests.gtk;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.tests.junit.SwtTestUtil;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Listener;
import org.eclipse.swt.widgets.Shell;
import org.junit.jupiter.api.Test;

/**
 * Display.getCursorLocation over an active ON_TOP popup on GTK3 Wayland, where no pointer can be placed: the test
 * compares it with the pointer moves the popup receives, so it runs while something moves the pointer over it.
 */
public class Test_GtkCursorLocation {

	@Test
	public void cursorLocationOverActivePopupMatchesPointerMoves() throws InterruptedException {
		assumeTrue(SwtTestUtil.isWayland() && SwtTestUtil.isGTK3(), "GTK3 on Wayland");
		Display display = Display.getDefault();
		Shell shell = new Shell(display);
		Point[] move = new Point[1], cursor = new Point[1];
		Listener listener = event -> {
			if (move[0] != null || !(event.widget instanceof Control control) || control.getShell() == shell) return;
			move[0] = control.toDisplay(event.x, event.y);
			cursor[0] = display.getCursorLocation();
		};
		try {
			shell.setFullScreen(true);
			shell.open();
			// a drop-down placed away from its parent's origin, which takes the activation
			Shell popup = new Shell(shell, SWT.NO_TRIM | SWT.ON_TOP);
			Point origin = shell.toDisplay(150, 120);
			Rectangle monitor = shell.getMonitor().getBounds();
			popup.setBounds(origin.x, origin.y, monitor.width, monitor.height);
			popup.setVisible(true);
			popup.setFocus();
			SwtTestUtil.processEvents(300, null);
			assumeTrue(display.getActiveShell() == popup, "the popup is active");
			display.addFilter(SWT.MouseMove, listener);
			SwtTestUtil.processEvents(3000, () -> move[0] != null);
			assumeTrue(move[0] != null, "the pointer moves over the popup");
			assertTrue(Math.abs(move[0].x - cursor[0].x) <= 10 && Math.abs(move[0].y - cursor[0].y) <= 10,
					"cursor location " + cursor[0] + " for a move at " + move[0]);
		} finally {
			display.removeFilter(SWT.MouseMove, listener);
			shell.dispose();
		}
	}
}
