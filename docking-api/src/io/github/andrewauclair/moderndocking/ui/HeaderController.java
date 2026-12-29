/*
Copyright (c) 2022 Andrew Auclair

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NON-INFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
 */
package io.github.andrewauclair.moderndocking.ui;

import io.github.andrewauclair.moderndocking.Dockable;
import io.github.andrewauclair.moderndocking.api.DockingAPI;
import io.github.andrewauclair.moderndocking.event.DockingEvent;
import io.github.andrewauclair.moderndocking.event.DockingListener;
import io.github.andrewauclair.moderndocking.event.MaximizeListener;
import io.github.andrewauclair.moderndocking.internal.DockingListeners;
import io.github.andrewauclair.moderndocking.settings.Settings;

import java.awt.Component;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.SwingUtilities;

/**
 * Controller for the header of dockables. Responsible for controlling the state of all buttons on the header.
 */
public class HeaderController implements MaximizeListener, DockingListener {
	/**
	 * The dockable this header controller references
	 */
	private final Dockable dockable;
	/**
	 * The docking instance the dockable belongs to
	 */
	private final DockingAPI docking;

	/**
	 * The header model controlled
	 */
	private final HeaderModel model;

	/**
	 * The header UI
	 */
	private DockingHeaderUI ui;

	// double-click on the header toggles the maximize state of the dockable
	private final MouseAdapter doubleClickListener = new MouseAdapter() {
		@Override
		public void mouseClicked(MouseEvent e) {
			if (e.getClickCount() == 2 && SwingUtilities.isLeftMouseButton(e) && Settings.doubleClickMaximizes() && model.isMaximizeAllowed()) {
				toggleMaximize();
			}
		}
	};

	/**
	 * Create a new header controller for a dockable
	 *
	 * @param dockable The dockable this header controller uses
	 * @param docking The docking instance the dockable belongs to
	 * @param model The header model for the dockable
	 */
	public HeaderController(Dockable dockable, DockingAPI docking, HeaderModel model) {
		this.dockable = dockable;
		this.docking = docking;
		this.model = model;

		DockingListeners.addMaximizeListener(this);
		DockingListeners.addDockingListener(this);
	}

	/**
	 * Change the header UI we're controlling
	 *
	 * @param ui New header UI
	 */
	public void setUI(DockingHeaderUI ui) {
		this.ui = ui;

		if (ui instanceof JComponent) {
			attachDoubleClick((JComponent) ui);
		}
	}

	// attach the double-click listener to the header and all of its non-button children.
	// mouse events go to the deepest component, so the listener is needed on each level
	private void attachDoubleClick(JComponent component) {
		component.addMouseListener(doubleClickListener);

		for (Component child : component.getComponents()) {
			if (child instanceof JComponent && !(child instanceof JButton)) {
				attachDoubleClick((JComponent) child);
			}
		}
	}

	private void detachDoubleClick(JComponent component) {
		component.removeMouseListener(doubleClickListener);

		for (Component child : component.getComponents()) {
			if (child instanceof JComponent && !(child instanceof JButton)) {
				detachDoubleClick((JComponent) child);
			}
		}
	}

	/**
	 * Remove the docking listeners that we've added
	 */
	public void removeListeners() {
		DockingListeners.removeMaximizeListener(this);
		DockingListeners.removeDockingListener(this);

		if (ui instanceof JComponent) {
			detachDoubleClick((JComponent) ui);
		}
	}

	/**
	 * Flip the auto-hide flag
	 */
	public void toggleAutoHide() {
		docking.toggleAutoHide(dockable);
	}

	/**
	 * Launch the dockable in a new window
	 */
	public void newWindow() {
		docking.newWindow(dockable);
	}

	/**
	 * Detach the dockable into a new window, or attach it back to its old place when it is already detached
	 */
	public void toggleWindow() {
		if (model.isFloating()) {
			docking.attachDockable(dockable);
		}
		else {
			docking.newWindow(dockable);
		}
	}

	/**
	 * Maximize the dockable, or restore it if it is already maximized
	 */
	public void toggleMaximize() {
		docking.toggleMaximize(dockable);
	}

	/**
	 * Minimize the dockable
	 */
	public void minimize() {
		docking.minimize(dockable);
	}

	/**
	 * Maximize the dockable
	 */
	public void maximize() {
		docking.maximize(dockable);
	}

	/**
	 * Close the dockable
	 */
	public void close() {
		if (dockable.requestClose()) {
			docking.closeDockable(dockable);
		}
	}

	@Override
	public void maximized(Dockable dockable, boolean maximized) {
		ui.update();
	}

	@Override
	public void dockingChange(DockingEvent e) {
		ui.update();
	}
}
