/*******************************************************************************
 * Copyright (c) 2000, 2019 IBM Corporation and others.
 *
 * This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *     IBM Corporation - initial API and implementation
 *******************************************************************************/
package org.eclipse.swt.tests.junit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Canvas;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.List;
import org.eclipse.swt.widgets.Listener;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Text;
import org.eclipse.swt.widgets.Widget;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;


/**
 * Automated Test Suite for class org.eclipse.swt.widgets.Composite
 *
 * @see org.eclipse.swt.widgets.Composite
 */
public class Test_org_eclipse_swt_widgets_Composite extends Test_org_eclipse_swt_widgets_Scrollable {

Composite composite;

@Override
@BeforeEach
public void setUp() {
	super.setUp();
	composite = new Composite(shell, 0);
	super.setWidget(composite);
}

@Override
@Test
public void test_ConstructorLorg_eclipse_swt_widgets_CompositeI() {
	assertThrows(IllegalArgumentException.class, () -> new Composite(null, 0), "No exception thrown for parent == null");

	int[] cases = {SWT.H_SCROLL, SWT.V_SCROLL, SWT.H_SCROLL | SWT.V_SCROLL};
	for (int style : cases)
		composite = new Composite(shell, style);
}

@Test
public void test_redrawIIIIZ_allRepaintsChildren() throws InterruptedException {
	Shell host = new Shell(shell.getDisplay());
	try {
		host.setLayout(new FillLayout());
		Canvas canvas = new Canvas(host, SWT.NONE);
		int[] paints = new int[1];
		canvas.addListener(SWT.Paint, _ -> paints[0]++);
		host.setSize(200, 150);
		host.open();
		SwtTestUtil.processEvents(1000, () -> false);
		int before = paints[0];
		assertTrue(before > 0, "no initial paint");
		host.redraw(0, 0, 200, 150, true);
		SwtTestUtil.processEvents(3000, () -> paints[0] > before);
		assertTrue(paints[0] > before, "child not repainted by redraw(..., true)");
	} finally {
		host.dispose();
	}
}

@Test
public void test_getChildren() {
	assertArrayEquals(new Control[]{}, composite.getChildren());
	Composite c1 = new Composite(composite, 0);
	assertArrayEquals(new Control[]{c1}, composite.getChildren());

	List c2 = new List(composite, 0);
	assertArrayEquals(new Control[]{c1, c2}, composite.getChildren());

	Button c3 = new Button(composite, 0);
	assertArrayEquals(new Control[]{c1, c2, c3}, composite.getChildren());

	c2.dispose();
	assertArrayEquals(new Control[]{c1, c3}, composite.getChildren());

	Control[] children = composite.getChildren();
	for (Control element : children)
		element.dispose();

	assertArrayEquals(new Control[]{}, composite.getChildren());
}


@Test
public void test_setVisibility_and_sizing() {

	// Note: This test needs it's own shell/composite because original bug is only
	// reproduced if composite has style SWT.BORDER. (the setup() creates one without border).
	Shell visibilityShell = new Shell();
	visibilityShell.setSize(500, 500);
	Composite visibilityComposite = new Composite(visibilityShell, SWT.BORDER);

	visibilityShell.setLayout(new FillLayout());
	visibilityComposite.setLayout(new FillLayout());

	Button button = new Button(visibilityComposite, SWT.PUSH);
	button.setText("Test Button");

	visibilityComposite.setVisible(false);
	visibilityComposite.setVisible(true);

	visibilityShell.layout();

// 	  // Useful for troubleshooting:											   // should be like:
//    System.out.println("Shell size : " + visibilityShell.getSize().toString());  // >> 500,500
//    System.out.println("SComp size : " + visibilityComposite.getSize().toString()); // >> 500, 463
//    System.out.println("Button size: " + button.getSize().toString());			  // >> 500,463

	Point compSize = visibilityComposite.getSize();
	assertTrue(compSize.x > 100 && compSize.y > 100); // If this is 1x1 or 0x0 then there was some fault in layout.
	visibilityShell.dispose();
}

@Test
@Tag("gtk4-wayland-todo")
public void test_setFocus_toChild_afterOpen() {
	Text focusChild = new Text(composite, SWT.NONE);
	SwtTestUtil.waitShellActivate(shell::open, shell);
	composite.setFocus();
	assertTrue(focusChild.isFocusControl());
}

@Test
@Tag("gtk4-wayland-todo")
public void test_setFocus_toChild_beforeOpen() {
	Text focusChild = new Text(composite, SWT.NONE);
	composite.setFocus();
	SwtTestUtil.waitShellActivate(shell::open, shell);
	assertTrue(focusChild.isFocusControl());
}

@Test
@Tag("gtk4-wayland-todo")
public void test_setFocus_withInvisibleChild() {
	final AtomicReference<Boolean> wasSetFocusCalledOnInvisibleChildWidget = new AtomicReference<>(false);
	Composite invisibleChildWidget = new Composite(composite, SWT.NONE) {
		@Override
		public boolean setFocus() {
			wasSetFocusCalledOnInvisibleChildWidget.set(true);
			return super.setFocus();
		}
	};
	invisibleChildWidget.setVisible(false);
	SwtTestUtil.waitShellActivate(shell::open, shell);

	composite.setFocus();
	assertFalse(wasSetFocusCalledOnInvisibleChildWidget.get());
}

@Test
@Tag("gtk4-wayland-todo")
public void test_setFocus_withVisibleAndInvisibleChild() {
	final AtomicReference<Boolean> wasSetFocusCalledOnInvisibleChildWidget = new AtomicReference<>(false);
	Composite invisibleChildWidget = new Composite(composite, SWT.NONE) {
		@Override
		public boolean setFocus() {
			wasSetFocusCalledOnInvisibleChildWidget.set(true);
			return super.setFocus();
		}
	};
	invisibleChildWidget.setVisible(false);
	Composite visibleChildWidget = new Composite(composite, SWT.NONE);
	SwtTestUtil.waitShellActivate(shell::open, shell);

	composite.setFocus();
	assertFalse(wasSetFocusCalledOnInvisibleChildWidget.get());
	assertTrue(getElementExpectedToHaveFocusAfterSetFocusOnParent(visibleChildWidget).isFocusControl());
}

@Test
public void test_focusEventsReportedToFocusedControlOnly() {
	Composite outer = new Composite(composite, SWT.NONE);
	outer.setLayout(new FillLayout());
	Text text = new Text(outer, SWT.SINGLE);
	ArrayList<Integer> outerEvents = new ArrayList<>();
	outer.addListener(SWT.FocusIn, e -> outerEvents.add(e.type));
	outer.addListener(SWT.FocusOut, e -> outerEvents.add(e.type));
	SwtTestUtil.waitShellActivate(shell::open, shell);

	text.setFocus();
	SwtTestUtil.processEvents();
	assumeTrue(text.isFocusControl(), "focus not granted in this environment");
	new Button(composite, SWT.PUSH).setFocus();
	SwtTestUtil.processEvents();

	assertTrue(outerEvents.isEmpty(), "composite got focus events of its child: " + outerEvents);
}

@Test
public void test_forceFocus_requestedFromFocusInListener() {
	Text first = new Text(composite, SWT.SINGLE);
	Text second = new Text(composite, SWT.SINGLE);
	Text third = new Text(composite, SWT.SINGLE);
	first.addListener(SWT.FocusIn, _ -> second.forceFocus());
	SwtTestUtil.waitShellActivate(shell::open, shell);

	third.setFocus();
	SwtTestUtil.processEvents();
	assumeTrue(third.isFocusControl(), "focus not granted in this environment");
	first.forceFocus();
	SwtTestUtil.processEvents();

	assertTrue(second.isFocusControl(), "focus handed over from the FocusIn listener was lost");
}

@Test
public void test_setBounds_hiddenChildInMirroredParentAfterResize() throws InterruptedException {
	assumeFalse(SwtTestUtil.isGTK4(), "a hidden widget reports empty bounds on GTK4");
	Composite mirrored = new Composite(shell, SWT.RIGHT_TO_LEFT);
	assumeTrue((mirrored.getStyle() & SWT.MIRRORED) != 0, "parent is not mirrored on this platform");
	mirrored.setBounds(0, 0, 200, 100);
	Button child = new Button(mirrored, SWT.PUSH);
	shell.open();
	SwtTestUtil.processEvents();
	child.setVisible(false);
	child.setBounds(10, 10, 50, 20);
	mirrored.setSize(300, 100);

	child.setBounds(110, 10, 50, 20);
	child.setVisible(true);
	SwtTestUtil.processEvents(300, () -> false);

	assertEquals(new Rectangle(110, 10, 50, 20), child.getBounds());
}

@Test
public void test_setSize_hiddenChildInMirroredParentAfterResize() {
	assumeFalse(SwtTestUtil.isGTK4(), "a hidden widget reports empty bounds on GTK4");
	Composite mirrored = new Composite(shell, SWT.RIGHT_TO_LEFT);
	assumeTrue((mirrored.getStyle() & SWT.MIRRORED) != 0, "parent is not mirrored on this platform");
	mirrored.setBounds(0, 0, 200, 100);
	Button child = new Button(mirrored, SWT.PUSH);
	shell.open();
	SwtTestUtil.processEvents();
	child.setVisible(false);
	child.setBounds(10, 10, 50, 20);
	mirrored.setSize(300, 100);

	child.setSize(50, 20);

	assertEquals(new Rectangle(10, 10, 50, 20), child.getBounds());
}

@Test
public void test_focusMovesBetweenCompositeAndChild() {
	Composite outer = new Composite(composite, SWT.NONE);
	outer.setLayout(new FillLayout());
	Text text = new Text(outer, SWT.SINGLE);
	ArrayList<String> events = new ArrayList<>();
	Listener log = e -> events.add((e.widget == outer ? "outer " : "text ") + (e.type == SWT.FocusIn ? "in" : "out"));
	outer.addListener(SWT.FocusIn, log);
	outer.addListener(SWT.FocusOut, log);
	text.addListener(SWT.FocusIn, log);
	text.addListener(SWT.FocusOut, log);
	SwtTestUtil.waitShellActivate(shell::open, shell);

	text.forceFocus();
	SwtTestUtil.processEvents();
	assumeTrue(text.isFocusControl(), "focus not granted in this environment");
	events.clear();

	outer.forceFocus();
	SwtTestUtil.processEvents();
	assumeTrue(outer.isFocusControl(), "composite cannot take the focus on this platform");
	assertEquals(1, Collections.frequency(events, "text out"), "text FocusOut: " + events);
	assertEquals(1, Collections.frequency(events, "outer in"), "composite FocusIn: " + events);

	events.clear();
	text.forceFocus();
	SwtTestUtil.processEvents();
	assertEquals(1, Collections.frequency(events, "outer out"), "composite FocusOut: " + events);
	assertEquals(1, Collections.frequency(events, "text in"), "text FocusIn: " + events);
}

@Test
public void test_setTabList$Lorg_eclipse_swt_widgets_Control() {
	Button button1 = new Button(composite, SWT.PUSH);
	Button button2 = new Button(composite, SWT.PUSH);
	Control[] tablist = new Control[] {button1, button2};
	composite.setTabList(tablist);
	assertArrayEquals(tablist, composite.getTabList());
	button1.dispose();
	button2.dispose();
}

/*
 * See https://github.com/eclipse-platform/eclipse.platform.swt/issues/2162
 */
@Test
public void test_bug2162_transparentStyle() {
	Composite c = new Composite(shell, SWT.TRANSPARENT);
	c.addPaintListener(_ -> {});

	shell.setLayout(new FillLayout());
	shell.open();
}

protected Composite getElementExpectedToHaveFocusAfterSetFocusOnParent(Composite visibleChild) {
	return visibleChild;
}

/* custom */
@Override
protected void setWidget(Widget w) {
	if (composite != null)
		composite.dispose();
	composite = (Composite)w;
	super.setWidget(w);
}
}
