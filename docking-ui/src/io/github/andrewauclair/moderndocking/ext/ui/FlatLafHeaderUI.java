/*
Copyright (c) 2022-2023 Andrew Auclair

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
package io.github.andrewauclair.moderndocking.ext.ui;

import com.formdev.flatlaf.extras.FlatSVGIcon;
import io.github.andrewauclair.moderndocking.internal.util.RotatedIcon;
import io.github.andrewauclair.moderndocking.ui.DefaultHeaderUI;
import io.github.andrewauclair.moderndocking.ui.DockingHeaderUI;
import io.github.andrewauclair.moderndocking.ui.DockingSettings;
import io.github.andrewauclair.moderndocking.ui.HeaderController;
import io.github.andrewauclair.moderndocking.ui.HeaderModel;
import java.awt.Color;
import javax.swing.Icon;

/**
 * Custom DefaultHeaderUI that uses SVG Icons for the title bar buttons when using FlatLaf
 */
public class FlatLafHeaderUI extends DefaultHeaderUI implements DockingHeaderUI {
	/**
	 * Tabs menu (dropdown) icon for the header. Uses an SVG icon for sharper icons
	 */
	private final FlatSVGIcon settingsIcon = new FlatSVGIcon(FlatLafHeaderUI.class.getResource("/ui_ext_icons/tabs-menu.svg"));

	/**
	 * Window (detach) icon for the header. Uses an SVG icon for sharper icons
	 */
	private final FlatSVGIcon windowIcon = new FlatSVGIcon(FlatLafHeaderUI.class.getResource("/ui_ext_icons/detach.svg"));

	/**
	 * Attach icon, shown on the window button when the dockable is in its own window
	 */
	private final FlatSVGIcon attachIcon = new FlatSVGIcon(FlatLafHeaderUI.class.getResource("/ui_ext_icons/attach.svg"));

	/**
	 * Pin (auto hide) icon for the header. Uses an SVG icon for sharper icons
	 */
	private final FlatSVGIcon pinIcon = new FlatSVGIcon(FlatLafHeaderUI.class.getResource("/ui_ext_icons/pin.svg"));

	/**
	 * Horizontal pin icon, shown when auto hide (pin) is active
	 */
	private final Icon pinHorizontalIcon = new RotatedIcon(pinIcon, RotatedIcon.Rotate.DOWN);

	/**
	 * Close icon for the header. Uses an SVG icon for sharper icons
	 */
	private final FlatSVGIcon closeIcon = new FlatSVGIcon(FlatLafHeaderUI.class.getResource("/ui_ext_icons/close.svg"));

	/**
	 * Construct a new FlatLafHeaderUI
	 *
	 * @param headerController Header controller to use for this UI
	 * @param headerModel Header model to use for this UI
	 */
	public FlatLafHeaderUI(HeaderController headerController, HeaderModel headerModel) {
		super(headerController, headerModel);

		if (!settingsIcon.hasFound()) {
			throw new RuntimeException("tabs-menu.svg icon not found");
		}

		if (!windowIcon.hasFound()) {
			throw new RuntimeException("detach.svg icon not found");
		}

		if (!attachIcon.hasFound()) {
			throw new RuntimeException("attach.svg icon not found");
		}

		if (!pinIcon.hasFound()) {
			throw new RuntimeException("pin.svg icon not found");
		}

		if (!closeIcon.hasFound()) {
			throw new RuntimeException("close.svg icon not found");
		}

		setBackground(DockingSettings.getHeaderBackground());
		Color foreground = DockingSettings.getHeaderForeground();

		setIconColor(foreground);
	}

	private void setIconColor(Color color) {
		// the Swing UI can call setForeground before the subclass fields are created
		if (settingsIcon != null) {
			settingsIcon.setColorFilter(new FlatSVGIcon.ColorFilter(ignored -> color));
		}
		if (windowIcon != null) {
			windowIcon.setColorFilter(new FlatSVGIcon.ColorFilter(ignored -> color));
		}
		if (attachIcon != null) {
			attachIcon.setColorFilter(new FlatSVGIcon.ColorFilter(ignored -> color));
		}
		if (pinIcon != null) {
			pinIcon.setColorFilter(new FlatSVGIcon.ColorFilter(ignored -> color));
		}
		if (closeIcon != null) {
			closeIcon.setColorFilter(new FlatSVGIcon.ColorFilter(ignored -> color));
		}
	}

	@Override
	protected void init() {
		super.init();

		// the same four icons as the Qt (ADS) title bar: dropdown, window, pin, close
		settings.setIcon(settingsIcon);
		close.setIcon(closeIcon);
		updatePinButton();
		updateWindowButton();
	}

	@Override
	protected Icon pinIcon(boolean active) {
		return active ? pinHorizontalIcon : pinIcon;
	}

	@Override
	protected Icon detachIcon() {
		return windowIcon;
	}

	@Override
	protected Icon attachIcon() {
		return attachIcon;
	}

	@Override
	public void setForeground(Color fg) {
		super.setForeground(fg);

		if (fg != null) {
			setIconColor(fg);
		}
	}
}
