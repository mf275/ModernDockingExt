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
package io.github.andrewauclair.moderndocking.internal;

import io.github.andrewauclair.moderndocking.Dockable;
import io.github.andrewauclair.moderndocking.api.DockingAPI;
import io.github.andrewauclair.moderndocking.api.RootDockingPanelAPI;
import io.github.andrewauclair.moderndocking.internal.floating.TempFloatingFrame;
import io.github.andrewauclair.moderndocking.ui.DockingSettings;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsConfiguration;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.Insets;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Toolkit;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import javax.swing.BorderFactory;
import javax.swing.JFrame;
import javax.swing.JLayeredPane;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import javax.swing.WindowConstants;

/**
 * This class is used when a floating dockable is dropped outside any existing frames.
 * <p>
 * The window has no native title bar. It uses a small rounded title bar at the top instead,
 * with a title, minimize, maximize and close buttons. Drag the bar to move the window and
 * drag the outer edge of the window to resize it.
 */
public class FloatingFrame extends JFrame {
	/**
	 * Space between the window edge and the content. Also the area used to resize the window.
	 */
	private static final int WINDOW_MARGIN = 6;
	/**
	 * The width in pixels around the window edge that starts a resize drag
	 */
	private static final int RESIZE_EDGE = 6;
	private static final int MIN_WIDTH = 240;
	private static final int MIN_HEIGHT = 140;
	private static final int CORNER_RADIUS = 12;

	private final DockingAPI docking;
	/**
	 * The root docking panel for this floating frame
	 */
	private RootDockingPanelAPI root;

	private FloatingTitleBar titleBar;
	private JPanel windowPanel;

	private boolean disposed = false;
	private boolean maximized = false;
	private Rectangle restoreBounds;

	// resize state
	private int resizeEdge = 0;
	private Point resizeStartScreen;
	private Rectangle resizeStartBounds;

	/**
	 * Create a new floating frame
	 *
	 * @param docking The docking instance this frame belongs to
	 */
	public FloatingFrame(DockingAPI docking) {
		this.docking = docking;
		initializeWindow();
		root = createRoot();

		docking.configureAutoHide(this, JLayeredPane.MODAL_LAYER, true);

		pack();
		setLocationRelativeTo(docking.getMainWindow());
		setVisible(true);
	}

	/**
	 * Create a new floating frame with size, location, and state
	 *
	 * @param docking The docking instance this frame belongs to
	 * @param location The location of the frame
	 * @param size The size of the frame
	 * @param state The state of the frame
	 */
	public FloatingFrame(DockingAPI docking, Point location, Dimension size, int state) {
		this.docking = docking;
		initializeWindow();
		root = createRoot();

		setLocation(location);
		setSize(clampToScreen(size));
		setExtendedState(state);

		docking.configureAutoHide(this, JLayeredPane.MODAL_LAYER, true);

		setVisible(true);
	}

	/**
	 * Create a new floating frame. this is used when calling Docking.newWindow or when restoring the layout from a file
	 *
	 * @param docking The docking instance this window belongs to
	 * @param dockable The dockable the window will contain
	 * @param location The screen location where the dockable panel should be placed
	 * @param size The size of the dockable panel
	 * @param state The state of the window
	 */
	public FloatingFrame(DockingAPI docking, Dockable dockable, Point location, Dimension size, int state) {
		this.docking = docking;
		initializeWindow();
		root = createRoot();

		setLocation(location);
		setSize(clampToScreen(new Dimension(size.width + WINDOW_MARGIN * 2, size.height + WINDOW_MARGIN * 2 + titleBarHeight())));

		docking.configureAutoHide(this, JLayeredPane.MODAL_LAYER, true);

		setVisible(true);

		finalizeSize(dockable, new Point(location), size);
	}

	/**
	 * Create a floating frame from a temporary frame as a result of docking
	 *
	 * @param docking The docking instance this window belongs to
	 * @param dockable The dockable the window will contain
	 * @param floatingFrame The floating frame to set the frame size and location from
	 */
	public FloatingFrame(DockingAPI docking, Dockable dockable, TempFloatingFrame floatingFrame) {
		this.docking = docking;
		initializeWindow();
		root = createRoot();

		// size the frame to the dockable size + the border size of the frame
		Dimension size = DockingInternal.get(docking).getWrapper(dockable).getDisplayPanel().getSize();

		setSize(clampToScreen(new Dimension(size.width + WINDOW_MARGIN * 2, size.height + WINDOW_MARGIN * 2 + titleBarHeight())));
		setLocation(floatingFrame.getLocation());

		// allow pinning on this frame
		docking.configureAutoHide(this, JLayeredPane.MODAL_LAYER, true);

		// finally, dock the dockable and show this frame
		docking.dock(dockable, this);

		setVisible(true);

		Point onScreenPoint = floatingFrame.getLocation();
		Dimension onScreenSize = floatingFrame.getSize();

		finalizeSize(dockable, onScreenPoint, onScreenSize);
	}

	private int titleBarHeight() {
		return FloatingTitleBar.HEIGHT + FloatingTitleBar.GAP_BELOW;
	}

	// set up the undecorated window with the rounded custom title bar
	private void initializeWindow() {
		setLayout(new BorderLayout());
		setUndecorated(true);
		setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);

		if (docking.getMainWindow() != null) {
			setIconImages(docking.getMainWindow().getIconImages());
		}

		// use a transparent window so that the rounded corners of the content panel are visible
		boolean translucent = false;
		try {
			GraphicsDevice device = GraphicsEnvironment.getLocalGraphicsEnvironment().getDefaultScreenDevice();
			if (device.isWindowTranslucencySupported(GraphicsDevice.WindowTranslucency.PERPIXEL_TRANSLUCENT)) {
				setBackground(new Color(0, 0, 0, 0));
				translucent = true;
			}
		}
		catch (RuntimeException ignored) {
			// the platform does not support translucent windows, use the rounded panel inside an opaque window
		}

		windowPanel = new FloatingWindowPanel(translucent);
		windowPanel.setLayout(new BorderLayout());
		windowPanel.setBorder(BorderFactory.createEmptyBorder(WINDOW_MARGIN, WINDOW_MARGIN, WINDOW_MARGIN, WINDOW_MARGIN));

		titleBar = new FloatingTitleBar(this);

		JPanel top = new JPanel(new BorderLayout());
		top.setOpaque(false);
		top.add(titleBar, BorderLayout.CENTER);
		top.setBorder(BorderFactory.createEmptyBorder(0, 0, FloatingTitleBar.GAP_BELOW, 0));

		windowPanel.add(top, BorderLayout.NORTH);
		setContentPane(windowPanel);

		// the outer edge of the window panel is used to resize the undecorated window
		MouseAdapter resizeHandler = new MouseAdapter() {
			@Override
			public void mouseMoved(MouseEvent e) {
				setCursor(Cursor.getPredefinedCursor(cursorForEdge(edgeAt(e.getPoint()))));
			}

			@Override
			public void mouseExited(MouseEvent e) {
				setCursor(Cursor.getDefaultCursor());
			}

			@Override
			public void mousePressed(MouseEvent e) {
				if (!SwingUtilities.isLeftMouseButton(e)) {
					return;
				}

				int edge = edgeAt(e.getPoint());

				if (edge == 0) {
					return;
				}

				if (maximized) {
					// a maximized window is only restored by dragging its title bar
					return;
				}

				resizeEdge = edge;
				resizeStartScreen = e.getLocationOnScreen();
				resizeStartBounds = getBounds();
			}

			@Override
			public void mouseDragged(MouseEvent e) {
				if (resizeEdge == 0 || resizeStartBounds == null) {
					return;
				}

				int dx = e.getXOnScreen() - resizeStartScreen.x;
				int dy = e.getYOnScreen() - resizeStartScreen.y;

				Rectangle bounds = new Rectangle(resizeStartBounds);

				if ((resizeEdge & EDGE_EAST) != 0) {
					bounds.width = Math.max(MIN_WIDTH, resizeStartBounds.width + dx);
				}
				if ((resizeEdge & EDGE_SOUTH) != 0) {
					bounds.height = Math.max(MIN_HEIGHT, resizeStartBounds.height + dy);
				}
				if ((resizeEdge & EDGE_WEST) != 0) {
					bounds.width = Math.max(MIN_WIDTH, resizeStartBounds.width - dx);
					bounds.x = resizeStartBounds.x + resizeStartBounds.width - bounds.width;
				}
				if ((resizeEdge & EDGE_NORTH) != 0) {
					bounds.height = Math.max(MIN_HEIGHT, resizeStartBounds.height - dy);
					bounds.y = resizeStartBounds.y + resizeStartBounds.height - bounds.height;
				}

				setBounds(bounds);
			}

			@Override
			public void mouseReleased(MouseEvent e) {
				resizeEdge = 0;
				resizeStartScreen = null;
				resizeStartBounds = null;
			}
		};
		windowPanel.addMouseListener(resizeHandler);
		windowPanel.addMouseMotionListener(resizeHandler);
	}

	private RootDockingPanelAPI createRoot() {
		// create and add the root
		RootDockingPanelAPI rootPanel = new RootDockingPanelAPI(docking, this){};
		rootPanel.setOpaque(false);
		rootPanel.setBorder(BorderFactory.createEmptyBorder(0, 2, 2, 2));
		windowPanel.add(rootPanel, BorderLayout.CENTER);
		return rootPanel;
	}

	private static final int EDGE_NORTH = 1;
	private static final int EDGE_SOUTH = 2;
	private static final int EDGE_WEST = 4;
	private static final int EDGE_EAST = 8;

	private int edgeAt(Point point) {
		int width = windowPanel.getWidth();
		int height = windowPanel.getHeight();
		int edge = 0;

		if (point.y <= RESIZE_EDGE) {
			edge |= EDGE_NORTH;
		}
		else if (point.y >= height - RESIZE_EDGE) {
			edge |= EDGE_SOUTH;
		}

		if (point.x <= RESIZE_EDGE) {
			edge |= EDGE_WEST;
		}
		else if (point.x >= width - RESIZE_EDGE) {
			edge |= EDGE_EAST;
		}

		return edge;
	}

	private int cursorForEdge(int edge) {
		switch (edge) {
			case EDGE_NORTH:
				return Cursor.N_RESIZE_CURSOR;
			case EDGE_SOUTH:
				return Cursor.S_RESIZE_CURSOR;
			case EDGE_WEST:
				return Cursor.W_RESIZE_CURSOR;
			case EDGE_EAST:
				return Cursor.E_RESIZE_CURSOR;
			case EDGE_NORTH | EDGE_WEST:
				return Cursor.NW_RESIZE_CURSOR;
			case EDGE_NORTH | EDGE_EAST:
				return Cursor.NE_RESIZE_CURSOR;
			case EDGE_SOUTH | EDGE_WEST:
				return Cursor.SW_RESIZE_CURSOR;
			case EDGE_SOUTH | EDGE_EAST:
				return Cursor.SE_RESIZE_CURSOR;
			default:
				return Cursor.DEFAULT_CURSOR;
		}
	}

	/**
	 * Check if the frame is maximized by its title bar button
	 *
	 * @return Is the frame maximized?
	 */
	boolean isMaximizedWindow() {
		return maximized;
	}

	/**
	 * Maximize the window to the current screen, or restore it when it is already maximized
	 */
	void toggleMaximize() {
		if (maximized) {
			restoreFromMaximize(-1);
		}
		else {
			maximizeWindow();
		}
	}

	private void maximizeWindow() {
		restoreBounds = getBounds();

		GraphicsConfiguration gc = getGraphicsConfiguration();
		Rectangle screenBounds;

		if (gc != null) {
			screenBounds = gc.getBounds();
			Insets insets = Toolkit.getDefaultToolkit().getScreenInsets(gc);
			screenBounds = new Rectangle(screenBounds.x + insets.left, screenBounds.y + insets.top,
					screenBounds.width - insets.left - insets.right, screenBounds.height - insets.top - insets.bottom);
		}
		else {
			screenBounds = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
		}

		maximized = true;
		setBounds(screenBounds);
		if (titleBar != null) {
			titleBar.setMaximized(true);
		}
	}

	/**
	 * Restore the window from its maximized size
	 *
	 * @param cursorX The screen X position of the mouse that drags the title bar, or -1 to keep the old location
	 */
	void restoreFromMaximize(int cursorX) {
		if (!maximized) {
			return;
		}

		double fraction = 0.5;
		if (cursorX >= 0 && getWidth() > 0) {
			fraction = Math.max(0.05, Math.min(0.95, (cursorX - getX()) / (double) getWidth()));
		}

		Rectangle target = restoreBounds;

		if (target == null) {
			GraphicsConfiguration gc = getGraphicsConfiguration();
			Rectangle screen = gc != null ? gc.getBounds() : GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
			target = new Rectangle(screen.x + 80, screen.y + 60, Math.max(MIN_WIDTH, (int) (screen.width * 0.6)), Math.max(MIN_HEIGHT, (int) (screen.height * 0.6)));
		}

		maximized = false;
		setBounds(target);
		if (titleBar != null) {
			titleBar.setMaximized(false);
		}

		if (cursorX >= 0) {
			setLocation(cursorX - (int) (fraction * target.width), target.y);
		}
	}

	/**
	 * Minimize the window to the task bar
	 */
	void minimizeWindow() {
		setExtendedState(getExtendedState() | ICONIFIED);
	}

	/**
	 * The title bar close button was pressed
	 */
	void closeWindow() {
		dispose();
	}

	private Dimension clampToScreen(Dimension d) {
		if (d == null) {
			return d;
		}
		Rectangle bounds = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
		int w = Math.min(d.width, bounds.width);
		int h = Math.min(d.height, bounds.height);
		if (w < 1) {
			w = 1;
		}
		if (h < 1) {
			h = 1;
		}
		return new Dimension(w, h);
	}

	private void finalizeSize(Dockable dockable, Point targetPanelPoint, Dimension targetPanelSize) {
		SwingUtilities.invokeLater(() -> {
			validate();

			// adjust the floating frame such that the dockable is in the correct location
			DisplayPanel displayPanel = DockingInternal.get(docking).getWrapper(dockable).getDisplayPanel();

			// the panel may already be back in its window, or gone, before this runs
			Component parent = displayPanel.getParent();

			if (parent == null || !displayPanel.isShowing()) {
				return;
			}

			Point point = displayPanel.getLocation();
			SwingUtilities.convertPointToScreen(point, parent);

			Point finalPoint = new Point(this.getX() - (point.x - targetPanelPoint.x), this.getY() - (point.y - targetPanelPoint.y));

			// make sure we keep the new frame on the screen
			finalPoint.y = Math.max(0, finalPoint.y);

			setLocation(finalPoint);

			Dimension currentPanelSize = displayPanel.getSize();
			Dimension currentFrameSize = getSize();

			int baseW = currentPanelSize.width > 0 ? currentPanelSize.width : 1;
			int baseH = currentPanelSize.height > 0 ? currentPanelSize.height : 1;
			Dimension newSize = new Dimension(currentFrameSize.width - baseW + targetPanelSize.width, currentFrameSize.height - baseH + targetPanelSize.height);
			setSize(clampToScreen(newSize));
		});
	}

	/**
	 * Get the root panel
	 *
	 * @return Root of the floating frame
	 */
	public RootDockingPanelAPI getRoot() {
		return root;
	}

	@Override
	public void setTitle(String title) {
		super.setTitle(title);

		if (titleBar != null) {
			titleBar.setTitle(title);
		}
	}

	@Override
	public void dispose() {
		if (disposed) {
			return;
		}
		disposed = true;

		// put the dockables of this window back where they came from before the window is removed.
		// the regular undock path would attach them and then undock them again, which loses the panels.
		if (docking != null && !DockingInternal.isDeregistering(docking)) {
			List<Dockable> dockables = new ArrayList<>();

			for (Dockable dockable : docking.getDockables()) {
				try {
					if (DockingInternal.get(docking).getWrapper(dockable).getWindow() == this) {
						dockables.add(dockable);
					}
				}
				catch (RuntimeException ignored) {
					// the dockable is not registered anymore
				}
			}

			for (Dockable dockable : dockables) {
				try {
					if (docking.isDocked(dockable) && docking.isFloating(dockable)) {
						docking.attachDockable(dockable);
					}
				}
				catch (RuntimeException ignored) {
					// the dockable could not be restored, continue with the others
				}
			}
		}

		// deregister the root panel now that we're disposing this frame
		docking.deregisterDockingPanel(this);

		super.dispose();
	}

	/**
	 * Content panel of the floating window. Paints a rounded background so that the window has
	 * rounded corners when the platform supports translucent windows.
	 */
	private static class FloatingWindowPanel extends JPanel {
		private final boolean translucent;

		FloatingWindowPanel(boolean translucent) {
			this.translucent = translucent;
			setOpaque(false);
		}

		@Override
		protected void paintComponent(Graphics g) {
			Graphics2D g2 = (Graphics2D) g.create();

			g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

			int width = getWidth();
			int height = getHeight();

			Color fill = UIManager.getColor("Panel.background");
			if (fill == null) {
				fill = DockingSettings.getHeaderBackground();
			}
			if (fill == null) {
				fill = Color.WHITE;
			}

			Color border = UIManager.getColor("Component.borderColor");
			if (border == null) {
				border = DockingSettings.getHighlighterNotSelectedBorder();
			}
			if (border == null) {
				border = Color.GRAY;
			}

			if (translucent) {
				g2.setColor(fill);
				g2.fillRoundRect(0, 0, width - 1, height - 1, CORNER_RADIUS, CORNER_RADIUS);

				g2.setColor(border);
				g2.drawRoundRect(0, 0, width - 1, height - 1, CORNER_RADIUS, CORNER_RADIUS);
			}

			g2.dispose();
		}
	}
}
