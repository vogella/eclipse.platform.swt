/*******************************************************************************
 * Copyright (c) 2026 Contributors to the Eclipse Foundation
 *
 * This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package org.eclipse.swt.tests.cocoa;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.ImageData;
import org.eclipse.swt.widgets.Display;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Cocoa specific regression tests for {@link GC}.
 */
public class Test_cocoa_GC {

	private Display display;

	@BeforeEach
	public void setUp() {
		display = Display.getDefault();
	}

	@AfterEach
	public void tearDown() {
		display.dispose();
	}

	@Test
	public void test_copyArea_displayGC_toImage() {
		GC gc = new GC(display);
		Image image = new Image(display, 50, 40);
		try {
			gc.copyArea(image, 0, 0);
			assertTrue(!image.isDisposed());
			assertEquals(50, image.getBounds().width);
			assertEquals(40, image.getBounds().height);
			ImageData data = image.getImageData();
			assertEquals(50, data.width);
			assertEquals(40, data.height);
		} finally {
			image.dispose();
			gc.dispose();
		}
	}
}
