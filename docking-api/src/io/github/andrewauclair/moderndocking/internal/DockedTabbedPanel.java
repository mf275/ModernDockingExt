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
package io.github.andrewauclair.moderndocking.internal;

import io.github.andrewauclair.moderndocking.Dockable;
import io.github.andrewauclair.moderndocking.DockableTabPreference;
import io.github.andrewauclair.moderndocking.DockingRegion;
import io.github.andrewauclair.moderndocking.api.DockingAPI;
import io.github.andrewauclair.moderndocking.event.DockingEvent;
import io.github.andrewauclair.moderndocking.event.DockingListener;
import io.github.andrewauclair.moderndocking.internal.DockingListeners;
import io.github.andrewauclair.moderndocking.internal.floating.DockedTabbedPanelFloatListener;
import io.github.andrewauclair.moderndocking.internal.floating.FloatListener;
import io.github.andrewauclair.moderndocking.internal.floating.Floating;
import io.github.andrewauclair.moderndocking.settings.Settings;
import io.github.andrewauclair.moderndocking.ui.DockingSettings;
import io.github.andrewauclair.moderndocking.ui.HeaderIcons;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.dnd.DragGestureListener;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.function.IntConsumer;
import javax.swing.BorderFactory;
import javax.swing.Icon;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import javax.swing.event.ChangeEvent;
import javax.swing.event.ChangeListener;

/**
 * DockingPanel that has a JTabbedPane inside its center
 */
public class DockedTabbedPanel extends DockingPanel implements ChangeListener {
	/**
	 * Wrapper objects of the contained dockables in this tabbed panel
	 */
	private final List<DockableWrapper> panels = new ArrayList<>();

	private int previousSelectedIndex = -1;

	/**
	 * The listener using this tabbed panel
	 */
	private FloatListener floatListener;
	/**
	 * Pin (auto hide) button in the trailing component, when tabs are at the top
	 */
	private JButton pinButton;
	/**
	 * Updates the pin button when the auto hide state changes, for example from the header menu
	 */
	private final DockingListener dockingListener = new DockingListener() {
		@Override
		public void dockingChange(DockingEvent e) {
			updatePinButton();
		}
	};
	/**
	 * All the drag listeners tied to this tabbed panel
	 */
	private List<DragGestureListener> listeners = new ArrayList<>();

	/**
	 * The JTabbedPane to display
	 */
	private final CustomTabbedPane tabs = new CustomTabbedPane();
	/**
	 * The docking instance this tabbed panel is tied to
	 */
	private final DockingAPI docking;

	/**
	 * The anchor this tabbed panel belongs to
	 */
	private String anchor = "";

	/**
	 * The parent of this DockedTabbedPanel
	 */
	private DockingPanel dockedParent;

	/**
	 * Trailing title bar button that detaches the selected tab into its own window, or attaches it back
	 */
	private JButton windowButton;

	private static Icon settingsIcon = new ImageIcon(Objects.requireNonNull(DockedTabbedPanel.class.getResource("/api_icons/settings.png")));

	/**
	 * Create a new instance of DockedTabbedPanel
	 *
	 * @param docking The docking instance
	 * @param dockable The first dockable in the tabbed pane
	 * @param anchor The anchor associated with this docking panel
	 */
	public DockedTabbedPanel(DockingAPI docking, DockableWrapper dockable, String anchor) {
		this.docking = docking;
		this.anchor = anchor;
		setLayout(new BorderLayout());

		// set the initial border. Docking handles the border after this using a global AWT listener
		setNotSelectedBorder();

		// we only support tabs on top if we have FlatLaf because we can add a trailing component for our menu
		boolean usingFlatLaf = tabs.getUI().getClass().getPackageName().startsWith("com.formdev.flatlaf");

		if (Settings.alwaysDisplayTabsMode() && usingFlatLaf) {
			tabs.setTabPlacement(JTabbedPane.TOP);
		}
		else {
			tabs.setTabPlacement(JTabbedPane.BOTTOM);
		}

		tabs.setTabLayoutPolicy(Settings.getTabLayoutPolicy());

		if (Settings.alwaysDisplayTabsMode()) {
			configureTrailingComponent();
		}

		add(tabs, BorderLayout.CENTER);

		// middle-click on a tab closes it, respecting the closable state and requestClose()
		tabs.addMouseListener(new MouseAdapter() {
			@Override
			public void mousePressed(MouseEvent e) {
				if (Settings.middleClickClosesTab() && SwingUtilities.isMiddleMouseButton(e)) {
					int index = tabs.indexAtLocation(e.getX(), e.getY());

					if (index != -1 && index < panels.size()) {
						Dockable dockable = panels.get(index).getDockable();

						if (dockable.isClosable() && dockable.requestClose()) {
							docking.closeDockable(dockable);
						}
					}
				}
			}
		});

		addPanel(dockable);
	}

	public static void setSettingsIcon(Icon icon) {
		settingsIcon = icon;
	}

	private void configureTrailingComponent() {
		JPanel panel = new JPanel(new BorderLayout());

		// the four title bar buttons, in the same order as the Qt (ADS) title bar:
		// tabs menu (dropdown), window (detach), pin (auto hide) and close.
		// Every button acts on the CURRENTLY SELECTED dockable of the tab group.
		JButton menu = new JButton(HeaderIcons.dropdown());
		JButton windowBtn = new JButton(HeaderIcons.window());
		JButton pinBtn = new JButton(HeaderIcons.pin());
		JButton closeBtn = new JButton(HeaderIcons.close());

		setupButton(menu);
		setupButton(windowBtn);
		setupButton(pinBtn);
		setupButton(closeBtn);

		menu.setToolTipText("List All Tabs");
		windowBtn.setToolTipText("Detach");
		windowButton = windowBtn;
		pinButton = pinBtn;
		closeBtn.setToolTipText("Close");

		menu.addActionListener(e -> {
			DockableWrapper dockable = panels.get(tabs.getSelectedIndex());

			if (dockable != null) {
				dockable.getHeaderUI().displaySettingsMenu(menu);
			}
		});

		windowBtn.addActionListener(e -> {
			DockableWrapper dockable = panels.get(tabs.getSelectedIndex());
			if (dockable == null) {
				return;
			}
			Dockable d = dockable.getDockable();
			if (docking.isFloating(d)) {
				// a detached panel goes back to its old place
				docking.attachDockable(d);
			}
			else if (d.isFloatingAllowed()) {
				docking.newWindow(d);
			}
		});

		pinBtn.addActionListener(e -> {
			DockableWrapper dockable = panels.get(tabs.getSelectedIndex());
			if (dockable == null) {
				return;
			}
			Dockable d = dockable.getDockable();
			if (!d.isAutoHideAllowed()) {
				return;
			}
			docking.toggleAutoHide(d);
			updatePinButton();
		});

		closeBtn.addActionListener(e -> {
			DockableWrapper dockable = panels.get(tabs.getSelectedIndex());
			if (dockable != null && dockable.getDockable().isClosable() && dockable.getDockable().requestClose()) {
				docking.closeDockable(dockable.getDockable());
			}
		});

		// keep the buttons together at the right edge of the tab bar
		JPanel buttons = new JPanel(new GridBagLayout());
		GridBagConstraints gbc = new GridBagConstraints();
		gbc.gridy = 0;
		gbc.gridx = 0;
		gbc.weightx = 0.0;
		gbc.fill = GridBagConstraints.NONE;
		buttons.add(menu, gbc);
		gbc.gridx = 1;
		buttons.add(windowBtn, gbc);
		gbc.gridx = 2;
		buttons.add(pinBtn, gbc);
		gbc.gridx = 3;
		buttons.add(closeBtn, gbc);

		panel.add(buttons, BorderLayout.EAST);

		updateWindowButton();
		updatePinButton();
		SwingUtilities.invokeLater(() -> {
			updateWindowButton();
			updatePinButton();
		});

		tabs.putClientProperty("JTabbedPane.trailingComponent", panel);
		tabs.putClientProperty("JTabbedPane.tabCloseCallback", (IntConsumer) tabIndex -> {
			Dockable dockable = panels.get(tabIndex).getDockable();

			if (dockable.requestClose()) {
				docking.closeDockable(dockable);
			}
		});
	}

	// show the detach icon for a docked tab and the attach icon for a tab in its own window
	private void updateWindowButton() {
		if (windowButton == null) {
			return;
		}

		int index = tabs.getSelectedIndex();
		boolean floating = index >= 0 && index < panels.size() && docking.isFloating(panels.get(index).getDockable());

		windowButton.setIcon(floating ? HeaderIcons.attach() : HeaderIcons.window());
		windowButton.setToolTipText(floating ? "Attach" : "Detach");
	}

	// the horizontal pin shows that auto hide is active for the selected tab
	private void updatePinButton() {
		if (pinButton == null) {
			return;
		}

		int index = tabs.getSelectedIndex();
		boolean active = index >= 0 && index < panels.size()
				&& (docking.isAutoHidden(panels.get(index).getDockable()) || docking.isAutoHidePending(panels.get(index).getDockable()));

		pinButton.setIcon(active ? HeaderIcons.pinHorizontal() : HeaderIcons.pin());
		pinButton.setToolTipText(active ? "Unpin" : "Pin / auto hide");
	}

	// sets the button up for being on a toolbar
	private void setupButton(JButton button) {
		Color color = DockingSettings.getHeaderBackground();
		button.setBackground(color);
		button.setBorder(BorderFactory.createEmptyBorder(2, 2, 2, 2));
		button.setFocusable(false);
		button.setOpaque(false);
		button.setContentAreaFilled(false);

		button.addMouseListener(new MouseAdapter() {
			@Override
			public void mouseEntered(MouseEvent e) {
				button.setContentAreaFilled(true);
				button.setOpaque(true);
			}

			@Override
			public void mouseExited(MouseEvent e) {
				button.setContentAreaFilled(false);
				button.setOpaque(false);
			}
		});
	}

	@Override
	public void addNotify() {
		super.addNotify();

		tabs.addChangeListener(this);

		previousSelectedIndex = tabs.getSelectedIndex();

		floatListener = new DockedTabbedPanelFloatListener(docking, this, tabs);
		DockingListeners.addDockingListener(dockingListener);

		updateWindowButton();
		updatePinButton();
	}

	@Override
	public void removeNotify() {
		tabs.removeChangeListener(this);
		DockingListeners.removeDockingListener(dockingListener);

		floatListener = null;

		super.removeNotify();
	}

	/**
	 * Add a new panel to this tabbed panel.
	 *
	 * @param dockable The dockable to add
	 */
	public void addPanel(DockableWrapper dockable) {
		panels.add(dockable);
		tabs.add(dockable.getDockable().getTabText(), dockable.getDisplayPanel());

		DragGestureListener draggingFromTabPanel = dge -> {
			Point dragOrigin = new Point(dge.getDragOrigin());
			SwingUtilities.convertPointToScreen(dragOrigin, dge.getComponent());

			int targetTabIndex = tabs.getTargetTabIndex(dragOrigin, true);

			if (targetTabIndex != -1) {
				DockableWrapper dockableWrapper = panels.get(targetTabIndex);

				if (dockableWrapper == dockable) {
					dockableWrapper.getFloatListener().startDrag(dge);
				}
			}
		};
		listeners.add(draggingFromTabPanel);

		dockable.getFloatListener().addAlternateDragSource(tabs, draggingFromTabPanel);

		DockableTabPreference tabPreference = Settings.defaultTabPreference();

		// we only support tabs on top if we have FlatLaf because we can add a trailing component for our menu
		boolean usingFlatLaf = tabs.getUI().getClass().getPackageName().startsWith("com.formdev.flatlaf");

		if (tabPreference == DockableTabPreference.TOP_ALWAYS && usingFlatLaf) {
			tabs.setTabPlacement(SwingConstants.TOP);
		}
		else if (tabPreference == DockableTabPreference.BOTTOM_ALWAYS) {
			tabs.setTabPlacement(SwingConstants.BOTTOM);
		}
		else if (tabPreference == DockableTabPreference.TOP && usingFlatLaf) {
			// in the normal top preference case, only switch if we add a dockable that prefers the top tab position
			if (dockable.getDockable().getTabPreference() == DockableTabPreference.TOP) {
				tabs.setTabPlacement(SwingConstants.TOP);
			}
		}

		// if any of the dockables use top tab position, switch this tabbedpanel to top tabs
//		if (tabs.getTabPlacement() != SwingConstants.TOP && dockable.getDockable().getTabPosition() == SwingConstants.TOP) {
//			tabs.setTabPlacement(SwingConstants.TOP);
//		}

		tabs.setToolTipTextAt(tabs.getTabCount() - 1, dockable.getDockable().getTabTooltip());
		tabs.setIconAt(tabs.getTabCount() - 1, dockable.getDockable().getIcon());
		tabs.setSelectedIndex(tabs.getTabCount() - 1);

		if (Settings.alwaysDisplayTabsMode() && dockable.getDockable().isClosable()) {
			dockable.getDisplayPanel().putClientProperty("JTabbedPane.tabClosable", true);
		}

		dockable.setParent(this);
		dockable.setAnchor(anchor);
	}

	/**
	 * Remove a panel from this DockedTabbedPanel. This is done when the dockable is closed or docked elsewhere
	 *
	 * @param dockable The dockable to remove
	 */
	public void removePanel(DockableWrapper dockable) {
		if (panels.contains(dockable)) {
			int index = panels.indexOf(dockable);

			dockable.getFloatListener().removeAlternateDragSource(listeners.get(index));
			listeners.remove(index);

			// adjust our previously selected tab value based on the index we're about to remove
			if (index < previousSelectedIndex) {
				previousSelectedIndex--;
			}
			else if (index == previousSelectedIndex) {
				previousSelectedIndex = -1;
			}

			panels.remove(dockable);
			tabs.remove(dockable.getDisplayPanel());

			dockable.setParent(null);
			dockable.setHidden(false);
		}
	}

	/**
	 * Get a list of the dockables in this tabbed panel
	 *
	 * @return List of persistent IDs of dockable tabs
	 */
	public List<DockableWrapper> getDockables() {
		return Collections.unmodifiableList(panels);
	}

	@Override
	public String getAnchor() {
		return anchor;
	}

	@Override
	public void setAnchor(String anchor) {
		this.anchor = anchor;
	}

	@Override
	public void setParent(DockingPanel parent) {
		this.dockedParent = parent;
	}

	@Override
	public void dock(Dockable dockable, DockingRegion region, double dividerProportion) {
		DockableWrapper wrapper = DockingInternal.get(docking).getWrapper(dockable);
		wrapper.setWindow(panels.get(0).getWindow());

		if (region == DockingRegion.CENTER) {
			addPanel(wrapper);
		}
		else {
			DockedSplitPanel split = new DockedSplitPanel(docking, panels.get(0).getWindow(), anchor);
			dockedParent.replaceChild(this, split);

			DockingPanel newPanel;

			if (wrapper.isAnchor()) {
				newPanel = new DockedAnchorPanel(docking, wrapper);
			}
			else if (Settings.alwaysDisplayTabsMode()) {
				newPanel = new DockedTabbedPanel(docking, wrapper, anchor);
			}
			else {
				newPanel = new DockedSimplePanel(docking, wrapper, anchor);
			}

			if (region == DockingRegion.EAST || region == DockingRegion.SOUTH) {
				split.setLeft(this);
				split.setRight(newPanel);
				dividerProportion = 1.0 - dividerProportion;
			}
			else {
				split.setLeft(newPanel);
				split.setRight(this);
			}

			if (region == DockingRegion.EAST || region == DockingRegion.WEST) {
				split.setOrientation(JSplitPane.HORIZONTAL_SPLIT);
			}
			else {
				split.setOrientation(JSplitPane.VERTICAL_SPLIT);
			}

			split.setDividerLocation(dividerProportion);
		}

		revalidate();
		repaint();
	}

	/**
	 * Move a dockable to a new tab index. Used to put an unpinned tab back in its old place.
	 *
	 * @param dockable The dockable to move
	 * @param index The new tab index
	 */
	public void moveTab(Dockable dockable, int index) {
		DockableWrapper wrapper = DockingInternal.get(docking).getWrapper(dockable);
		int current = panels.indexOf(wrapper);

		if (current == -1 || current == index) {
			return;
		}

		removePanel(wrapper);

		index = Math.max(0, Math.min(index, panels.size()));

		// tabs can only be added to the end, so pull out the tabs after the target index and add them again later
		List<DockableWrapper> after = new ArrayList<>();

		while (panels.size() > index) {
			DockableWrapper next = panels.get(index);
			removePanel(next);
			after.add(next);
		}

		addPanel(wrapper);

		for (DockableWrapper next : after) {
			addPanel(next);
		}

		tabs.setSelectedIndex(index);
		docking.getAppState().persist();
	}

	/**
	 * Dock a dockable at the specific index. Other dockables will be moved to the right one index
	 *
	 * @param dockable The dockable to dock
	 * @param index The index to dock at
	 */
	public void dockAtIndex(Dockable dockable, int index) {
		DockableWrapper wrapper = DockingInternal.get(docking).getWrapper(dockable);
		wrapper.setWindow(panels.get(0).getWindow());

		addPanel(DockingInternal.get(docking).getWrapper(dockable));

		if (index != -1) {
			int lastIndex = tabs.getTabCount() - 1;

			for (int i = index; i < lastIndex; i++) {
				DockableWrapper panel = panels.get(index);

				removePanel(panel);
				addPanel(panel);
			}

			tabs.setSelectedIndex(index);
		}
	}

	@Override
	public void undock(Dockable dockable) {
		removePanel(DockingInternal.get(docking).getWrapper(dockable));

		if (!Floating.isFloatingTabbedPane() && !Settings.alwaysDisplayTabsMode() && panels.size() == 1 && dockedParent != null && panels.get(0).getDockable().getTabPreference() != DockableTabPreference.TOP) {
			DockableWrapper remaining = panels.get(0);

			if (remaining.isHidden()) {
				remaining.setHidden(false);
				DockingListeners.fireShownEvent(remaining.getDockable());
			}

			dockedParent.replaceChild(this, new DockedSimplePanel(docking, remaining, anchor));
		}

		// protect against bad instances when failing to restore a layout
		if (dockedParent != null && panels.isEmpty()) {
			DockableWrapper anchorWrapper = DockingInternal.get(docking).getAnchor(anchor);

			anchor = "";

			if (anchorWrapper == null || !DockingComponentUtils.isAnchorEmpty(docking, anchorWrapper.getDockable())) {
				dockedParent.removeChild(this);
			}
			else {
				anchor = "";
				dockedParent.replaceChild(this, new DockedAnchorPanel(docking, anchorWrapper));
				anchorWrapper.setWindow(DockingInternal.get(docking).getWrapper(dockable).getWindow());
			}
		}
	}

	@Override
	public void replaceChild(DockingPanel child, DockingPanel newChild) {
		// no-op, docked tab can't have panel children, wrappers only
	}

	@Override
	public void removeChild(DockingPanel child) {
		// no-op, docked tab can't have panel children, wrappers only
	}

	public List<DockingPanel> getChildren() {
		return Collections.emptyList();
	}

	private void setNotSelectedBorder() {
		Color color = UIManager.getColor("Component.borderColor");

		setBorder(
				BorderFactory.createCompoundBorder(
						BorderFactory.createEmptyBorder(1, 1, 1, 1),
						BorderFactory.createLineBorder(color, 1)
				)
		);
	}

	/**
	 * Set the specified dockable as the selected tab in the tab pane
	 *
	 * @param dockable Dockable to bring to front
	 */
	public void bringToFront(Dockable dockable) {
		for (int i = 0; i < panels.size(); i++) {
			DockableWrapper panel = panels.get(i);

			if (panel.getDockable() == dockable) {
				if (tabs.getSelectedIndex() != i) {
					if (tabs.getSelectedIndex() != -1) {
						DockableWrapper wrapper = panels.get(tabs.getSelectedIndex());
						wrapper.setHidden(true);
						DockingListeners.fireHiddenEvent(wrapper.getDockable());
					}
					DockableWrapper wrapper = panels.get(i);
					wrapper.setHidden(false);
					DockingListeners.fireShownEvent(wrapper.getDockable());
				}
				tabs.setSelectedIndex(i);
			}
		}

		updateWindowButton();
	}

	/**
	 * Get the persistent ID of the selected tab
	 *
	 * @return The persistent ID of the selected tab
	 */
	public String getSelectedTabID() {
		return panels.get(tabs.getSelectedIndex()).getDockable().getPersistentID();
	}

	/**
 * Forge v141: the dockable of the SELECTED tab (null when the tab
 * pane has no selection) - the app rail buttons ask this to decide
 * "switch to the tab" vs "hide the panel".
 *
 * @return The selected dockable or null
 */
public Dockable getSelectedDockable() {
int index = tabs.getSelectedIndex();
if (index < 0 || index >= panels.size()) {
return null;
}
return panels.get(index).getDockable();
}

public int getSelectedTabIndex() {
		return tabs.getSelectedIndex();
	}

	@Override
	public void stateChanged(ChangeEvent e) {
		docking.getAppState().persist();

		int selectedTab = tabs.getSelectedIndex();

		if (selectedTab == -1) {
			return;
		}

		if (!Floating.isFloating()) {
			if (previousSelectedIndex != -1 && previousSelectedIndex < panels.size() && previousSelectedIndex != selectedTab) {
				DockableWrapper previous = panels.get(previousSelectedIndex);
				previous.setHidden(true);
				DockingListeners.fireHiddenEvent(previous.getDockable());
			}

			DockableWrapper panel = panels.get(selectedTab);
			panel.setHidden(false);
			DockingListeners.fireShownEvent(panel.getDockable());
		}

		previousSelectedIndex = selectedTab;

		updateWindowButton();
		updatePinButton();
	}

	/**
	 * Check if this tabbed panel is using top tabs
	 *
	 * @return Are the tabs placed on the top?
	 */
	public boolean isUsingTopTabs() {
		return tabs.getTabPlacement() == JTabbedPane.TOP;
	}

	/**
	 * Check if this tabbed panel is using bottom tabs
	 *
	 * @return Are the tabs placed on the bottom?
	 */
	public boolean isUsingBottomTabs() {
		return tabs.getTabPlacement() == JTabbedPane.BOTTOM;
	}

	/**
	 * Get the tab component for a dockable
	 *
	 * @param wrapper The dockable to find
	 *
	 * @return The tab component or null
	 */
	public Component getTabForDockable(DockableWrapper wrapper) {
		for (int i = 0; i < panels.size(); i++) {
			DockableWrapper panel = panels.get(i);

			if (panel.getDockable() == wrapper.getDockable()) {
				return tabs.getTabComponentAt(i);
			}
		}
		return null;
	}

	public void updateTabInfo(Dockable dockable) {
		for (int i = 0; i < panels.size(); i++) {
			DockableWrapper panel = panels.get(i);

			if (panel.getDockable() == dockable) {
				tabs.setTitleAt(i, dockable.getTabText());
				tabs.setToolTipTextAt(i, dockable.getTabTooltip());

				Component tabComponent = tabs.getTabComponentAt(i);

				if (tabComponent instanceof JLabel) {
					((JLabel) tabComponent).setText(dockable.getTabText());
					((JLabel) tabComponent).setToolTipText(dockable.getTabTooltip());
				}
			}
		}
	}

	public int getTargetTabIndex(Point mousePosOnScreen) {
		return tabs.getTargetTabIndex(mousePosOnScreen, false);
	}

	/**
	 * Get the index of a specific panel
	 *
	 * @param displayPanel The panel to look for
	 * @return The index of the panel or -1 if not found
	 */
	public int getIndexOfPanel(DisplayPanel displayPanel) {
		for (int i = 0; i < panels.size(); i++) {
			if (panels.get(i).getDisplayPanel() == displayPanel) {
				return i;
			}
		}
		return -1;
	}

	/**
	 * Check if a drag has started in the "gutter" of a tabbed panel
	 *
	 * @param point The point of the drag
	 *
	 * @return Are we dragging from the tabbed panel?
	 */
	public boolean isDraggingFromTabGutter(Point point) {
		Rectangle boundsAt = tabs.getBoundsAt(0);

		return boundsAt.y <= point.y && (boundsAt.y + boundsAt.height) >= point.y;

	}
}
