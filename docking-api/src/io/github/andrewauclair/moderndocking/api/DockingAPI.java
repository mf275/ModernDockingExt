/*
Copyright (c) 2023-2024 Andrew Auclair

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
package io.github.andrewauclair.moderndocking.api;

import io.github.andrewauclair.moderndocking.Dockable;
import io.github.andrewauclair.moderndocking.DockableStyle;
import io.github.andrewauclair.moderndocking.DockingRegion;
import io.github.andrewauclair.moderndocking.event.DockingEvent;
import io.github.andrewauclair.moderndocking.event.DockingListener;
import io.github.andrewauclair.moderndocking.event.MaximizeListener;
import io.github.andrewauclair.moderndocking.event.NewFloatingFrameListener;
import io.github.andrewauclair.moderndocking.exception.NotDockedException;
import io.github.andrewauclair.moderndocking.exception.RootDockingPanelNotFoundException;
import io.github.andrewauclair.moderndocking.internal.floating.Floating;
import io.github.andrewauclair.moderndocking.internal.ActiveDockableHighlighter;
import io.github.andrewauclair.moderndocking.internal.DisplayPanel;
import io.github.andrewauclair.moderndocking.internal.DockableWrapper;
import io.github.andrewauclair.moderndocking.internal.DockedSplitPanel;
import io.github.andrewauclair.moderndocking.internal.DockedTabbedPanel;
import io.github.andrewauclair.moderndocking.internal.DockingComponentUtils;
import io.github.andrewauclair.moderndocking.internal.DockingInternal;
import io.github.andrewauclair.moderndocking.internal.DockingListeners;
import io.github.andrewauclair.moderndocking.internal.DockingPanel;
import io.github.andrewauclair.moderndocking.internal.FloatingFrame;
import io.github.andrewauclair.moderndocking.internal.InternalRootDockingPanel;
import io.github.andrewauclair.moderndocking.layouts.DockingLayoutNode;
import io.github.andrewauclair.moderndocking.layouts.DockingSimplePanelNode;
import io.github.andrewauclair.moderndocking.layouts.DockingSplitPanelNode;
import io.github.andrewauclair.moderndocking.layouts.DockingTabPanelNode;
import io.github.andrewauclair.moderndocking.layouts.DynamicDockableCreationListener;
import io.github.andrewauclair.moderndocking.layouts.WindowLayout;
import io.github.andrewauclair.moderndocking.settings.Settings;
import io.github.andrewauclair.moderndocking.ui.ToolbarLocation;

import java.awt.*;
import java.awt.event.AWTEventListener;
import java.awt.event.MouseEvent;
import java.beans.PropertyChangeListener;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JSplitPane;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;

/**
 * Single instance of the docking framework. Useful when a single JVM is to host multiple instances of an application
 * and docking should be handled separately for each of them
 */
public class DockingAPI {
    private final DockingInternal internals = new DockingInternal(this);

    // the applications main frame
    private Window mainWindow;

    // this may look unused, but we need to create an instance of it to make it work
    private final ActiveDockableHighlighter activeDockableHighlighter = new ActiveDockableHighlighter(this);

    private final AppStateAPI appState = new AppStateAPI(this);
    private final DockingStateAPI dockingState = new DockingStateAPI(this);

    private final LayoutPersistenceAPI layoutPersistence = new LayoutPersistenceAPI(this);

    // saved place (tab group, split position and size) of panels that are pinned to a side bar,
    // so that unpinning them puts them back where they were
    private final Map<String, AutoHideRestoreState> autoHideRestoreStates = new HashMap<>();

    // saved place (tab group, split position and size) of panels that are detached into their own window,
    // so that attaching them puts them back where they were
    private final Map<String, AutoHideRestoreState> detachRestoreStates = new HashMap<>();

    // saved layout of a window from before panels were closed, so that a closed panel goes back to its old place
    private final Map<Window, WindowLayout> closedLayoutSnapshots = new HashMap<>();

    // panels that the user closed; hiddenByClose is the part that was hidden with a tool bar button
    // and hiddenToSide is the part that was hidden to the side bar
    private final Set<String> closedPanels = new HashSet<>();
    private final Set<String> hiddenByClose = new HashSet<>();
    private final Set<String> hiddenToSide = new HashSet<>();

    // panels with auto hide enabled that hide when the user selects another panel (for example the editor)
    private final Set<String> pendingAutoHides = new HashSet<>();

    // what the close button does: close the panel, hide it with a tool bar button, or hide it to the side bar
    private CloseAction closeAction = CloseAction.HIDE_SIDE;

    // close button action for single dockables that differ from the global close action
    private final Map<String, CloseAction> dockableCloseActions = new HashMap<>();

    // hide pending panels when the user presses somewhere outside of them
    private final AWTEventListener pendingAutoHideListener = e -> {
        if (!pendingAutoHides.isEmpty() && e instanceof MouseEvent && e.getID() == MouseEvent.MOUSE_PRESSED) {
            onMousePressedWhileAutoHidePending(((MouseEvent) e).getLocationOnScreen());
        }
    };

    // listen for L&F changes so that we can update dockable panels properly when not displayed
    private final PropertyChangeListener propertyChangeListener = e -> {
        if ("lookAndFeel".equals(e.getPropertyName())) {
            SwingUtilities.invokeLater(internals::updateLAF);
        }
    };

    // update the title of floating windows to match the dockable that is currently displayed in them
    private final DockingListener floatingWindowTitleListener = new DockingListener() {
        @Override
        public void dockingChange(DockingEvent e) {
            Dockable dockable = e.getDockable();

            if (dockable == null) {
                return;
            }

            try {
                Window window = internals.getWrapper(dockable).getWindow();

                if (window instanceof FloatingFrame) {
                    ((FloatingFrame) window).setTitle(dockable.getTitleText());
                }
            }
            catch (RuntimeException ignored) {
                // the dockable is not registered, e.g. a failed dockable during a layout restore
            }
        }
    };

    public AppStateAPI getAppState() {
        return appState;
    }

    public DockingStateAPI getDockingState() {
        return dockingState;
    }

    public LayoutPersistenceAPI getLayoutPersistence() {
        return layoutPersistence;
    }

    /**
     * Create a new instance of the DockingAPI. Applications will use the single-app or multi-app Docking class
     *
     * @param mainWindow The main window for this docking instance
     */
    protected DockingAPI(Window mainWindow) {
        this.mainWindow = mainWindow;

        UIManager.addPropertyChangeListener(propertyChangeListener);

        DockingListeners.addDockingListener(floatingWindowTitleListener);

        Toolkit.getDefaultToolkit().addAWTEventListener(pendingAutoHideListener, AWTEvent.MOUSE_EVENT_MASK);

        if (!Settings.isUseExistingDragThreshold()) {
            System.setProperty("awt.dnd.drag.threshold", String.valueOf(Settings.getDragThreshold()));
        }
    }

    /**
     * Uninitialize the docking framework so that it can be initialized again with a new window
     */
    public void uninitialize() {
        Toolkit.getDefaultToolkit().removeAWTEventListener(pendingAutoHideListener);

        autoHideRestoreStates.clear();
        detachRestoreStates.clear();
        closedLayoutSnapshots.clear();
        closedPanels.clear();
        hiddenByClose.clear();
        hiddenToSide.clear();
        pendingAutoHides.clear();
        dockableCloseActions.clear();

        // deregister all dockables and panels
        deregisterAllDockables();
        deregisterAllDockingPanels();

        // remove reference to window so it can be cleaned up
        mainWindow = null;

        activeDockableHighlighter.removeListeners();

        DockingListeners.removeDockingListener(floatingWindowTitleListener);

        UIManager.removePropertyChangeListener(propertyChangeListener);

        DockingInternal.remove(this);
    }

    /**
     * Get a map of RootDockingPanels to their Windows
     *
     * @return map of root panels
     */
    public Map<Window, RootDockingPanelAPI> getRootPanels() {
        Map<Window, RootDockingPanelAPI> panels = new HashMap<>();
        internals.getRootPanels().forEach((window, internalRootDockingPanel) -> panels.put(window, internalRootDockingPanel.getRootPanel()));
        return panels;
    }

    /**
     * Get the main window instance
     *
     * @return main window
     */
    public Window getMainWindow() {
        return mainWindow;
    }

    /**
     * register a dockable with the framework
     *
     * @param dockable Dockable to register
     */
    public void registerDockable(Dockable dockable) {
        internals.registerDockable(dockable);
    }

    /**
     * Check if a dockable has already been registered
     *
     * @param persistentID The persistent ID to look for
     * @return Has the dockable been registered?
     */
    public boolean isDockableRegistered(String persistentID) {
        return getDockables().stream().anyMatch(dockable -> Objects.equals(persistentID, dockable.getPersistentID()));
    }

    /**
     * Dockables must be deregistered so it can be properly disposed
     *
     * @param dockable Dockable to deregister
     */
    public void deregisterDockable(Dockable dockable) {
        internals.setDeregistering(true);

        try {
            // make sure we undock the dockable from the UI before deregistering
            undock(dockable);

            internals.deregisterDockable(dockable);
        }
        finally {
            internals.setDeregistering(false);
        }
    }

    /**
     * Deregister all dockables that have been registered. This action will also undock all dockables.
     */
    public void deregisterAllDockables() {
        internals.setDeregistering(true);

        try {
            Set<Window> windows = new HashSet<>(getRootPanels().keySet());

            for (Window window : windows) {
                DockingComponentUtils.undockComponents(this, window);

                // only dispose this window if we created it
                if (window instanceof FloatingFrame) {
                    window.dispose();
                }
            }

            for (Dockable dockable : internals.getDockables()) {
                deregisterDockable(dockable);
            }
        }
        finally {
            internals.setDeregistering(false);
        }
    }

    public List<Dockable> getDockables() {
        return internals.getDockables();
    }

    /**
     * registration function for DockingPanel
     *
     * @param panel Panel to register
     * @param parent The parent frame of the panel
     */
    public void registerDockingPanel(RootDockingPanelAPI panel, JFrame parent) {
        internals.registerDockingPanel(panel, parent);
    }

    /**
     * Register a RootDockingPanel
     *
     * @param panel RootDockingPanel to register
     * @param parent The parent JDialog of the panel
     */
    public void registerDockingPanel(RootDockingPanelAPI panel, JDialog parent) {
        internals.registerDockingPanel(panel, parent);
    }

    /**
     * Deregister a docking root panel
     *
     * @param parent The parent of the panel that we're deregistering
     */
    public void deregisterDockingPanel(Window parent) {
        internals.deregisterDockingPanel(parent);
    }

    /**
     * Deregister all registered panels. Additionally, dispose any windows created by Modern Docking.
     */
    public void deregisterAllDockingPanels() {
        Set<Window> windows = new HashSet<>(getRootPanels().keySet());

        for (Window window : windows) {
            deregisterDockingPanel(window);

            // only dispose this window if we created it
            if (window instanceof FloatingFrame) {
                window.dispose();
            }
        }
    }

    public void registerDockingAnchor(Dockable anchor) {
        internals.registerDockingAnchor(anchor);
    }

    public void deregisterDockingAnchor(Dockable anchor) {
        internals.deregisterDockingAnchor(anchor);
    }

    /**
     * allows the user to configure auto hide per window. by default auto hide is only enabled on the frames the docking framework creates
     *
     * @param window The window to configure auto hide on
     * @param layer The layout to use for auto hide in the JLayeredPane
     * @param allow Whether auto hide is allowed on this Window
     */
    public void configureAutoHide(Window window, int layer, boolean allow) {
        if (!internals.getRootPanels().containsKey(window)) {
            throw new RootDockingPanelNotFoundException(window);
        }

        InternalRootDockingPanel root = DockingComponentUtils.rootForWindow(this, window);
        root.getRootPanel().setAutoHideSupported(allow);
        root.getRootPanel().setAutoHideLayer(layer);
    }

    /**
     * Check if auto hide is allowed for a dockable
     *
     * @param dockable Dockable to check
     * @return Whether the dockable can be auto hide
     */
    public boolean autoHideAllowed(Dockable dockable) {
        InternalRootDockingPanel root = DockingComponentUtils.rootForWindow(this, DockingComponentUtils.findWindowForDockable(this, dockable));

        return dockable.isAutoHideAllowed() && root.getRootPanel().isAutoHideSupported();
    }

    /**
     * Check if auto hide is allowed for a dockable
     *
     * @param dockable Dockable to check
     * @return Whether the dockable can be hidden
     */
    public boolean isAutoHideAllowed(Dockable dockable) {
        InternalRootDockingPanel root = DockingComponentUtils.rootForWindow(this, DockingComponentUtils.findWindowForDockable(this, dockable));

        return dockable.isAutoHideAllowed() && root.getRootPanel().isAutoHideSupported();
    }

    /**
     * docks a dockable to the center of the given window
     * <p>
     * NOTE: This will only work if the window root docking node is empty. Otherwise, this does nothing.
     *
     * @param persistentID The persistentID of the dockable to dock
     * @param window The window to dock into
     */
    public void dock(String persistentID, Window window) {
        dock(internals.getDockable(persistentID), window, DockingRegion.CENTER);
    }

    /**
     * docks a dockable to the center of the given window
     * <p>
     * NOTE: This will only work if the window root docking node is empty. Otherwise, this does nothing.
     *
     * @param dockable The dockable to dock
     * @param window The window to dock into
     */
    public void dock(Dockable dockable, Window window) {
        dock(dockable, window, DockingRegion.CENTER);
    }

    /**
     * docks a dockable into the specified region of the root of the window with 25% divider proportion
     *
     * @param persistentID The persistentID of the dockable to dock
     * @param window The window to dock into
     * @param region The region to dock into
     */
    public void dock(String persistentID, Window window, DockingRegion region) {
        dock(internals.getDockable(persistentID), window, region, 0.25);
    }

    /**
     * docks a dockable into the specified region of the root of the window with 25% divider proportion
     * <p>
     * NOTE: Nothing will be done if docking to the CENTER of the window and the window root panel is not empty
     *
     * @param dockable The dockable to dock
     * @param window The window to dock into
     * @param region The region to dock into
     */
    public void dock(Dockable dockable, Window window, DockingRegion region) {
        InternalRootDockingPanel root = internals.getRootPanels().get(window);

        if (root == null) {
            throw new RootDockingPanelNotFoundException(window);
        }

        if (!root.isEmpty() && region == DockingRegion.CENTER) {
            // can't dock here, so stop
            return;
        }

        dock(dockable, window, region, 0.25);
    }

    /**
     * docks a dockable into the specified region of the window with the specified divider proportion
     *
     * @param persistentID The persistentID of the dockable to dock
     * @param window The window to dock into
     * @param region The region to dock into
     * @param dividerProportion The proportion to use if docking in a split pane
     */
    public void dock(String persistentID, Window window, DockingRegion region, double dividerProportion) {
        dock(internals.getDockable(persistentID), window, region, dividerProportion);
    }

    /**
     * docks a dockable into the specified region of the window with the specified divider proportion
     *
     * @param dockable The dockable to dock
     * @param window The window to dock into
     * @param region The region to dock into
     * @param dividerProportion The proportion to use if docking in a split pane
     */
    public void dock(Dockable dockable, Window window, DockingRegion region, double dividerProportion) {
        InternalRootDockingPanel root = internals.getRootPanels().get(window);

        if (root == null) {
            throw new RootDockingPanelNotFoundException(window);
        }

        markShown(dockable);

        // Forge v155: a panel on the side rail leaves the rail before it is docked again
        if (isAutoHidden(dockable)) {
            removeFromSideBar(dockable);
        }

        // if the source is already docked we need to undock it before docking it again, otherwise we might steal it from its UI parent
        if (isDocked(dockable)) {
            DockableWrapper wrapper = internals.getWrapper(dockable);

            // capture the current window before undocking so we can detect a window change
            Window sourceWindow = wrapper.getWindow();

            wrapper.getParent().undock(dockable);

            DockingComponentUtils.removeIllegalFloats(this, sourceWindow);

            // dispose the window if we need to
            if (canDisposeWindow(sourceWindow) && internals.getRootPanels().get(sourceWindow).isEmpty() && !Floating.isFloating()) {
                deregisterDockingPanel(sourceWindow);
                sourceWindow.dispose();
            }

            // fire an undock event if the dockable is changing windows
            if (sourceWindow != window) {
                DockingListeners.fireUndockedEvent(dockable, false);
            }
        }

        root.dock(dockable, region, dividerProportion);

        internals.getWrapper(dockable).setWindow(window);

        // the panel is docked again, it no longer needs the place it had before it was detached
        if (!(window instanceof FloatingFrame)) {
            detachRestoreStates.remove(dockable.getPersistentID());
        }

        // fire a docked event when the component is actually added
        DockingListeners.fireDockedEvent(dockable);

        appState.persist();
    }

    /**
     * docks the target to the source in the specified region with 50% divider proportion
     *
     * @param sourcePersistentID The persistentID of the source dockable to dock the target dockable to
     * @param targetPersistentID The persistentID of the target dockable
     * @param region The region on the source dockable to dock into
     */
    public void dock(String sourcePersistentID, String targetPersistentID, DockingRegion region) {
        dock(internals.getDockable(sourcePersistentID), internals.getDockable(targetPersistentID), region, 0.5);
    }

    /**
     * docks the target to the source in the specified region with 50% divider proportion
     *
     * @param sourcePersistentID The persistentID of the source dockable to dock the target dockable to
     * @param target The target dockable
     * @param region The region on the source dockable to dock into
     */
    public void dock(String sourcePersistentID, Dockable target, DockingRegion region) {
        dock(internals.getDockable(sourcePersistentID), target, region, 0.5);
    }

    /**
     * docks the target to the source in the specified region with 50% divider proportion
     *
     * @param source The source dockable to dock the target dockable to
     * @param targetPersistentID The persistentID of the target dockable
     * @param region The region on the source dockable to dock into
     */
    public void dock(Dockable source, String targetPersistentID, DockingRegion region) {
        dock(source, internals.getDockable(targetPersistentID), region, 0.5);
    }

    /**
     * docks the target to the source in the specified region with 50% divider proportion
     *
     * @param source The source dockable to dock the target dockable to
     * @param target The target dockable
     * @param region The region on the source dockable to dock into
     */
    public void dock(Dockable source, Dockable target, DockingRegion region) {
        dock(source, target, region, 0.5);
    }

    /**
     * docks the target to the source in the specified region with the specified divider proportion
     *
     * @param sourcePersistentID The persistentID of the source dockable to dock the target dockable to
     * @param targetPersistentID The persistentID of the target dockable
     * @param region The region on the source dockable to dock into
     * @param dividerProportion The proportion to use if docking in a split pane
     */
    public void dock(String sourcePersistentID, String targetPersistentID, DockingRegion region, double dividerProportion) {
        dock(internals.getDockable(sourcePersistentID), internals.getDockable(targetPersistentID), region, dividerProportion);
    }

    /**
     * docks the target to the source in the specified region with the specified divider proportion
     *
     * @param source The source dockable to dock the target dockable to
     * @param target The target dockable
     * @param region The region on the source dockable to dock into
     * @param dividerProportion The proportion to use if docking in a split pane
     */
    public void dock(Dockable source, Dockable target, DockingRegion region, double dividerProportion) {
        if (!isDocked(target)) {
            throw new NotDockedException("Unable to dock dockable with persistent ID '" + source.getPersistentID() + "'", target);
        }

        markShown(source);

        // Forge v155: a panel on the side rail leaves the rail before it is docked again
        if (isAutoHidden(source)) {
            removeFromSideBar(source);
        }

        // if the source is already docked we need to undock it before docking it again, otherwise we might steal it from its UI parent
        if (isDocked(source)) {
            DockableWrapper wrapper = internals.getWrapper(source);

            // capture the current window before undocking so we can detect a window change
            Window sourceWindow = wrapper.getWindow();

            wrapper.getParent().undock(source);

            DockingComponentUtils.removeIllegalFloats(this, sourceWindow);

            // dispose the window if we need to
            if (canDisposeWindow(sourceWindow) && internals.getRootPanels().get(sourceWindow).isEmpty() && !Floating.isFloating()) {
                deregisterDockingPanel(sourceWindow);
                sourceWindow.dispose();
            }

            // fire an undock event if the dockable is changing windows
            if (sourceWindow != internals.getWrapper(target).getWindow()) {
                DockingListeners.fireUndockedEvent(source, false);
            }
        }

        DockableWrapper wrapper = internals.getWrapper(target);

        wrapper.getParent().dock(source, region, dividerProportion);

        internals.getWrapper(source).setWindow(wrapper.getWindow());
        internals.getWrapper(source).setRoot(internals.getRootPanels().get(wrapper.getWindow()));

        // the panel is docked again, it no longer needs the place it had before it was detached
        if (!(wrapper.getWindow() instanceof FloatingFrame)) {
            detachRestoreStates.remove(source.getPersistentID());
        }

        DockingListeners.fireDockedEvent(source);

        appState.persist();
    }

    /**
     * create a new FloatingFrame window for the given dockable, undock it from its current frame (if there is one) and dock it into the new frame
     *
     * @param persistentID The persistent ID of the dockable to float in a new window
     */
    public void newWindow(String persistentID) {
        newWindow(internals.getDockable(persistentID));
    }

    /**
     * create a new FloatingFrame window for the given dockable, undock it from its current frame (if there is one) and dock it into the new frame
     *
     * @param dockable The dockable to float in a new window
     */
    public void newWindow(Dockable dockable) {
        DisplayPanel displayPanel = internals.getWrapper(dockable).getDisplayPanel();

        // a maximized panel is restored first, so the main window keeps a valid layout
        if (isDocked(dockable) && isMaximized(dockable)) {
            minimize(dockable);
        }

        if (isDocked(dockable) && displayPanel.isShowing()) {
            Point location = displayPanel.getLocationOnScreen();
            Dimension size = displayPanel.getSize();

            newWindow(dockable, location, size);
        }
        else {
            // the dockable is hidden, closed or in a tab that is not visible: use the area of its panel or a default size
            Dimension size = null;
            Point location = null;

            if (isDocked(dockable)) {
                Component parent = internals.getWrapper(dockable).getParent() instanceof Component
                        ? (Component) internals.getWrapper(dockable).getParent()
                        : displayPanel.getParent();

                if (parent != null && parent.isShowing()) {
                    location = parent.getLocationOnScreen();
                    size = parent.getSize();
                }
            }

            if (location == null) {
                size = new Dimension(480, 320);
                location = new Point(getMainWindow().getX() + Math.max(0, (getMainWindow().getWidth() - size.width) / 2),
                        getMainWindow().getY() + Math.max(0, (getMainWindow().getHeight() - size.height) / 2));
            }

            newWindow(dockable, location, size);
        }
    }

    /**
     * Create a new FloatingFrame window for the given dockable, undock it from its current frame (if there is one) and dock it into the new frame
     *
     * @param persistentID The persistent ID of the dockable to float in a new window
     * @param location The screen location to display the new frame at
     * @param size The size of the new frame
     */
    public void newWindow(String persistentID, Point location, Dimension size) {
        newWindow(internals.getDockable(persistentID), location, size);
    }

    /**
     * Create a new FloatingFrame window for the given dockable, undock it from its current frame (if there is one) and dock it into the new frame
     *
     * @param dockable The dockable to float in a new window
     * @param location The screen location to display the new frame at
     * @param size The size of the new frame
     */
    public void newWindow(Dockable dockable, Point location, Dimension size) {
        FloatingFrame frame = new FloatingFrame(this, dockable, location, size, Frame.NORMAL);

        undock(dockable);
        dock(dockable, frame);

        SwingUtilities.invokeLater(() -> {
            bringToFront(dockable);

            DockingListeners.fireNewFloatingFrameEvent(frame, frame.getRoot(), dockable);
        });
    }

    /**
     * bring the specified dockable to the front if it is in a tabbed panel
     *
     * @param persistentID The persistent ID of the dockable
     */
    public void bringToFront(String persistentID) {
        bringToFront(internals.getDockable(persistentID));
    }

    /**
     * bring the specified dockable to the front if it is in a tabbed panel
     *
     * @param dockable Dockable to bring to the front
     */
    public void bringToFront(Dockable dockable) {
        if (!isDocked(dockable)) {
            throw new NotDockedException("Unable to bring dockable to the front ", dockable);
        }

        if (internals.getWrapper(dockable).getParent() instanceof DockedTabbedPanel) {
            DockedTabbedPanel tabbedPanel = (DockedTabbedPanel) internals.getWrapper(dockable).getParent();
            tabbedPanel.bringToFront(dockable);
        }
    }

    /**
     * Forge v141: is this dockable the FRONT (selected) dockable of its
     * tabbed panel? Dockables that sit alone in their panel always count
     * as front. The app side rail buttons use this to decide between
     * "switch to the tab" and "hide the panel" on a click.
     *
     * @param dockable Dockable to check
     * @return true when the dockable is the selected tab / alone
     */
    public boolean isSelectedDockable(Dockable dockable) {
        if (!isDocked(dockable)) {
            return false;
        }
        if (internals.getWrapper(dockable).getParent() instanceof DockedTabbedPanel) {
            DockedTabbedPanel tabbedPanel = (DockedTabbedPanel) internals.getWrapper(dockable).getParent();
            return tabbedPanel.getSelectedDockable() == dockable;
        }
        return true;
    }

    /**
     * undock a dockable
     *
     * @param persistentID The persistentID of the dockable to undock
     */
    public void undock(String persistentID) {
        undock(internals.getDockable(persistentID));
    }

    /**
     * undock a dockable
     *
     * @param dockable The dockable to undock
     */
    public void undock(Dockable dockable) {
        pendingAutoHides.remove(dockable.getPersistentID());

        // closing a panel in its own window first puts it back into the docking window
        if (isFloating(dockable) && !DockingInternal.isDeregistering(this)) {
            attachDockable(dockable);
        }

        internals.undock(dockable, false);
    }

    /**
     * Close a dockable with the close button. The close action decides what happens: the dockable is
     * closed, or it is hidden and the application shows a button to bring it back.
     *
     * @param persistentID The persistentID of the dockable to close
     */
    public void closeDockable(String persistentID) {
        closeDockable(internals.getDockable(persistentID));
    }

    /**
     * Close a dockable with the close button. The close action decides what happens: the dockable is
     * closed, or it is hidden and the application shows a button to bring it back.
     *
     * @param dockable The dockable to close
     */
    public void closeDockable(Dockable dockable) {
        if (dockable == null || !isDocked(dockable)) {
            return;
        }

        String id = dockable.getPersistentID();
        pendingAutoHides.remove(id);

        // a detached panel goes back to its old place first, then it is closed or hidden
        if (isFloating(dockable)) {
            attachDockable(dockable);
        }

        Window window = DockingComponentUtils.findWindowForDockable(this, dockable);

        if (window == null || !internals.getRootPanels().containsKey(window)) {
            undock(dockable);
            return;
        }

        CloseAction action = closeActionFor(id);

        if (action == CloseAction.HIDE_SIDE && !dockable.isAutoHideAllowed()) {
            // auto hide is not allowed for this dockable, use a tool bar button instead
            action = CloseAction.HIDE;
        }

        // remember the layout from before the first panel is closed, so that every closed panel
        // can go back to its old place later
        if (!closedLayoutSnapshots.containsKey(window)) {
            try {
                closedLayoutSnapshots.put(window, dockingState.getWindowLayout(window));
            }
            catch (RuntimeException ignored) {
                // the layout cannot be read, the saved place of the dockable is used instead
            }
        }

        closedPanels.add(id);

        if (action == CloseAction.HIDE_SIDE) {
            hiddenToSide.add(id);
            // take a fresh place for the restore when the panel comes back from the side bar
            autoHideRestoreStates.remove(id);
            // hide the dockable at the side where it was. The side bar button brings it back to its old place
            autoHideDockable(dockable);
            return;
        }

        if (action == CloseAction.HIDE) {
            hiddenByClose.add(id);
        }

        internals.undock(dockable, false);
    }

    private CloseAction closeActionFor(String persistentID) {
        CloseAction action = dockableCloseActions.get(persistentID);
        return action == null ? closeAction : action;
    }

    /**
     * Set what the close button does: close the dockable, hide it with a tool bar button,
     * or hide it to the side bar.
     *
     * @param closeAction Close action to use
     */
    public void setCloseAction(CloseAction closeAction) {
        this.closeAction = closeAction == null ? CloseAction.CLOSE : closeAction;
    }

    /**
     * Set what the close button does for one dockable. This overrides the global close action.
     *
     * @param dockable The dockable to set the close action for
     * @param closeAction Close action to use, or null to use the global close action
     */
    public void setCloseAction(Dockable dockable, CloseAction closeAction) {
        if (dockable == null) {
            return;
        }

        String id = dockable.getPersistentID();

        if (closeAction == null) {
            dockableCloseActions.remove(id);
        }
        else {
            dockableCloseActions.put(id, closeAction);
        }
    }

    /**
     * Get the close button action for one dockable.
     *
     * @param dockable The dockable to check
     * @return Close action that the close button uses for this dockable
     */
    public CloseAction getCloseAction(Dockable dockable) {
        return dockable == null ? closeAction : closeActionFor(dockable.getPersistentID());
    }

    /**
     * Get what the close button does.
     *
     * @return Close action
     */
    public CloseAction getCloseAction() {
        return closeAction;
    }

    /**
     * Check if a dockable was hidden with the close button (close action HIDE).
     *
     * @param dockable The dockable to check
     * @return Whether the dockable is hidden and waits for a button to bring it back
     */
    public boolean isHiddenByClose(Dockable dockable) {
        return dockable != null && hiddenByClose.contains(dockable.getPersistentID());
    }

    /**
     * Check if a dockable was hidden with the close button (close action HIDE).
     *
     * @param persistentID The persistentID of the dockable to check
     * @return Whether the dockable is hidden and waits for a button to bring it back
     */
    public boolean isHiddenByClose(String persistentID) {
        return hiddenByClose.contains(persistentID);
    }

    /**
     * Check if a dockable was closed with the close button (close action CLOSE).
     *
     * @param dockable The dockable to check
     * @return Whether the dockable is closed and waits to be shown again
     */
    public boolean isClosedByUser(Dockable dockable) {
        if (dockable == null) {
            return false;
        }

        String id = dockable.getPersistentID();
        return closedPanels.contains(id) && !hiddenByClose.contains(id) && !hiddenToSide.contains(id);
    }

    /**
     * check if a dockable is shown in its own floating window
     *
     * @param persistentID The persistentID of the dockable to check
     * @return Whether the dockable is in a floating window
     */
    public boolean isFloating(String persistentID) {
        return isFloating(internals.getDockable(persistentID));
    }

    /**
     * check if a dockable is shown in its own floating window
     *
     * @param dockable The dockable to check
     * @return Whether the dockable is in a floating window
     */
    public boolean isFloating(Dockable dockable) {
        if (dockable == null) {
            return false;
        }

        return internals.getWrapper(dockable).getWindow() instanceof FloatingFrame;
    }

    /**
     * put a detached dockable back into the docking window at the place it was before it was detached
     *
     * @param persistentID The persistentID of the dockable to attach
     */
    public void attachDockable(String persistentID) {
        attachDockable(internals.getDockable(persistentID));
    }

    /**
     * put a detached dockable back into the docking window at the place it was before it was detached
     *
     * @param dockable The dockable to attach
     */
    public void attachDockable(Dockable dockable) {
        if (!isFloating(dockable)) {
            return;
        }

        AutoHideRestoreState state = detachRestoreStates.remove(dockable.getPersistentID());
        restoreDockable(dockable, state, state == null ? null : state.restoreWindow);
    }

    /**
     * check if a dockable is currently docked
     *
     * @param persistentID The persistentID of the dockable to check
     * @return Whether the dockable is docked
     */
    public boolean isDocked(String persistentID) {
        return isDocked(internals.getDockable(persistentID));
    }

    /**
     * check if a dockable is currently docked
     *
     * @param dockable The dockable to check
     * @return Whether the dockable is docked
     */
    public boolean isDocked(Dockable dockable) {
        return internals.getWrapper(dockable).getParent() != null;
    }

    /**
     * check if a dockable is currently in the unpinned state
     *
     * @param persistentID The persistentID of the dockable to check
     * @return Whether the dockable is unpinned
     */
    public boolean isHidden(String persistentID) {
        return isHidden(internals.getDockable(persistentID));
    }

    /**
     * check if a dockable is currently in the unpinned state
     *
     * @param dockable The dockable to check
     * @return Whether the dockable is unpinned
     */
    public boolean isHidden(Dockable dockable) {
        return internals.getWrapper(dockable).isHidden();
    }

    /**
     * check if the window can be disposed. Windows can be disposed if they are not the main window and are not maximized
     *
     * @param window Window to check
     * @return Boolean indicating if the specified Window can be disposed
     */
    public boolean canDisposeWindow(Window window) {
        // don't dispose of any docking windows that are JDialogs
        if (window instanceof JDialog) {
            return false;
        }

        if (dockingState.maximizeRestoreLayout.containsKey(window)) {
            return false;
        }

        // only dispose this window if we created it
        return window instanceof FloatingFrame;
    }

    /**
     * checks if a dockable is currently maximized
     *
     * @param dockable The dockable to check
     * @return Whether the dockable is maximized
     */
    public boolean isMaximized(Dockable dockable) {
        return internals.getWrapper(dockable).isMaximized();
    }

    /**
     * maximizes a dockable
     *
     * @param dockable Dockable to maximize
     */
    public void maximize(Dockable dockable) {
        Window window = DockingComponentUtils.findWindowForDockable(this, dockable);
        InternalRootDockingPanel root = DockingComponentUtils.rootForWindow(this, window);

        // can only maximize one panel per root
        if (!dockingState.maximizeRestoreLayout.containsKey(window) && root != null) {
            internals.getWrapper(dockable).setMaximized(true);
            DockingListeners.fireMaximizeEvent(dockable, true);

            WindowLayout layout = dockingState.getWindowLayout(window);
            layout.setMaximizedDockable(dockable.getPersistentID());

            dockingState.maximizeRestoreLayout.put(window, layout);

            DockingComponentUtils.undockComponents(this, root);

            dock(dockable, window);
        }
    }

    /**
     * minimize a dockable if it is currently maximized
     *
     * @param dockable Dockable to minimize
     */
    public void minimize(Dockable dockable) {
        Window window = DockingComponentUtils.findWindowForDockable(this, dockable);

        // can only minimize if already maximized
        if (dockingState.maximizeRestoreLayout.containsKey(window)) {
            internals.getWrapper(dockable).setMaximized(false);
            DockingListeners.fireMaximizeEvent(dockable, false);

            dockingState.restoreWindowLayout(window, dockingState.maximizeRestoreLayout.get(window));

            dockingState.maximizeRestoreLayout.remove(window);

            internals.fireDockedEventForFrame(window);
        }
    }

    /**
     * maximize the dockable if it is not currently maximized, otherwise restore (minimize) it
     *
     * @param persistentID The persistentID of the dockable to toggle
     */
    public void toggleMaximize(String persistentID) {
        toggleMaximize(internals.getDockable(persistentID));
    }

    /**
     * maximize the dockable if it is not currently maximized, otherwise restore (minimize) it
     *
     * @param dockable Dockable to toggle the maximize state of
     */
    public void toggleMaximize(Dockable dockable) {
        if (isMaximized(dockable)) {
            minimize(dockable);
        }
        else {
            maximize(dockable);
        }
    }

    /**
     * Enable or disable auto hide for a dockable. When auto hide is enabled, the dockable stays in its place
     * until the user selects another panel (for example the editor to type). Then it moves to the side bar.
     * Pressing the pin again before that keeps the dockable in its place.
     *
     * @param persistentID The persistentID of the dockable to pin or unpin
     */
    public void toggleAutoHide(String persistentID) {
        toggleAutoHide(internals.getDockable(persistentID));
    }

    /**
     * Enable or disable auto hide for a dockable. When auto hide is enabled, the dockable stays in its place
     * until the user selects another panel (for example the editor to type). Then it moves to the side bar.
     * Pressing the pin again before that keeps the dockable in its place.
     *
     * @param dockable The dockable to pin or unpin
     */
    public void toggleAutoHide(Dockable dockable) {
        if (dockable == null) {
            return;
        }

        pendingAutoHides.remove(dockable.getPersistentID());

        if (isAutoHidden(dockable)) {
            autoShowDockable(dockable);
        }
        else if (isDocked(dockable) && dockable.isAutoHideAllowed()) {
            // v155: the pin button hides the panel right away
            attachFromFloatingWindow(dockable);

            if (isDocked(dockable) && !isAutoHidden(dockable)) {
                autoHideDockable(dockable);
            }
        }
    }

    /**
     * Enable auto hide for a dockable. The dockable stays in its place and moves to the side bar
     * when the user selects another panel (for example the editor to type).
     *
     * @param dockable The dockable to auto hide
     */
    public void requestAutoHide(Dockable dockable) {
        if (dockable == null || isAutoHidden(dockable) || !dockable.isAutoHideAllowed()) {
            return;
        }

        // a detached panel must first go back into the docking window, then auto hide is enabled
        attachFromFloatingWindow(dockable);

        if (!isDocked(dockable)) {
            return;
        }

        Window window = DockingComponentUtils.findWindowForDockable(this, dockable);
        InternalRootDockingPanel root = window == null ? null : internals.getRootPanels().get(window);

        if (root == null || !root.getRootPanel().isAutoHideSupported()) {
            return;
        }

        pendingAutoHides.add(dockable.getPersistentID());
        DockingListeners.fireShownEvent(dockable);
    }

    /**
     * Check if auto hide is enabled for a dockable but it is still waiting for the user to select another panel.
     *
     * @param dockable The dockable to check
     * @return Whether the dockable waits to be hidden
     */
    public boolean isAutoHidePending(Dockable dockable) {
        return dockable != null && pendingAutoHides.contains(dockable.getPersistentID());
    }

    // hide the panels that wait for auto hide when the user presses outside of them
    private void onMousePressedWhileAutoHidePending(Point screenPos) {
        if (pendingAutoHides.isEmpty()) {
            return;
        }

        Dockable pressed = DockingComponentUtils.findDockableAtScreenPos(this, screenPos);
        List<Dockable> toHide = new ArrayList<>();

        for (String id : new ArrayList<>(pendingAutoHides)) {
            if (!internals.hasDockable(id)) {
                pendingAutoHides.remove(id);
                continue;
            }

            Dockable candidate = internals.getDockable(id);

            if (candidate != pressed && isDocked(candidate)) {
                toHide.add(candidate);
            }
        }

        if (toHide.isEmpty()) {
            return;
        }

        // hide after the click is handled, so the editor gets the focus first
        SwingUtilities.invokeLater(() -> {
            for (Dockable candidate : toHide) {
                pendingAutoHides.remove(candidate.getPersistentID());

                if (isDocked(candidate) && !isAutoHidden(candidate)) {
                    autoHideDockable(candidate);
                }
            }
        });
    }

    // the dockable is shown again by a docking action: it is no longer closed
    private void markShown(Dockable dockable) {
        String id = dockable.getPersistentID();

        closedPanels.remove(id);
        hiddenByClose.remove(id);
        hiddenToSide.remove(id);
        pendingAutoHides.remove(id);

        if (closedPanels.isEmpty()) {
            closedLayoutSnapshots.clear();
        }
    }

    // put a panel that was closed back in its old place. The other closed panels stay closed.
    private void showClosedDockable(Dockable dockable) {
        String id = dockable.getPersistentID();
        Window window = findClosedWindow(id);
        WindowLayout layout = window == null ? null : closedLayoutSnapshots.get(window);

        closedPanels.remove(id);
        hiddenByClose.remove(id);
        hiddenToSide.remove(id);
        pendingAutoHides.remove(id);
        autoHideRestoreStates.remove(id);

        if (layout == null) {
            closedLayoutSnapshots.clear();

            AutoHideRestoreState state = detachRestoreStates.remove(id);
            restoreDockable(dockable, state, window);
            return;
        }

        // remove the still closed side bar panels from the tool bars first, the restore step docks them again
        for (String other : closedPanels) {
            if (!hiddenToSide.contains(other) || !internals.hasDockable(other)) {
                continue;
            }

            removeFromSideBar(internals.getDockable(other));
        }

        // put the whole window back like it was before the first panel was closed
        dockingState.restoreWindowLayout(window, layout);

        detachRestoreStates.remove(id);

        // the panels that are still closed stay closed
        boolean wasDeregistering = DockingInternal.isDeregistering(this);
        internals.setDeregistering(true);

        try {
            for (String other : new ArrayList<>(closedPanels)) {
                if (!internals.hasDockable(other)) {
                    continue;
                }

                Dockable otherDockable = internals.getDockable(other);

                if (hiddenToSide.contains(other)) {
                    // hide the panel to the side bar again, with a fresh place from the restored layout
                    autoHideRestoreStates.remove(other);

                    if (isDocked(otherDockable) && !isAutoHidden(otherDockable)) {
                        autoHideDockable(otherDockable);
                    }
                }
                else if (isDocked(otherDockable) && !isAutoHidden(otherDockable)) {
                    internals.undock(otherDockable, false);
                }
            }
        }
        finally {
            internals.setDeregistering(wasDeregistering);
        }

        if (closedPanels.isEmpty()) {
            closedLayoutSnapshots.clear();
        }

        if (isDocked(dockable) && internals.getWrapper(dockable).getParent() instanceof DockedTabbedPanel) {
            bringToFront(dockable);
        }

        appState.persist();
    }

    private Window findClosedWindow(String persistentID) {
        AutoHideRestoreState state = detachRestoreStates.get(persistentID);

        if (state != null && state.restoreWindow != null && closedLayoutSnapshots.containsKey(state.restoreWindow)) {
            return state.restoreWindow;
        }

        if (mainWindow != null && closedLayoutSnapshots.containsKey(mainWindow)) {
            return mainWindow;
        }

        return closedLayoutSnapshots.isEmpty() ? null : closedLayoutSnapshots.keySet().iterator().next();
    }

    public void autoShowDockable(Dockable dockable) {
        String id = dockable.getPersistentID();
        pendingAutoHides.remove(id);

        Window window = DockingComponentUtils.findWindowForDockable(this, dockable);
        InternalRootDockingPanel root = window == null ? null : internals.getRootPanels().get(window);
        DockableWrapper wrapper = internals.getWrapper(dockable);

        if (root != null && root.isDockableHidden(dockable)) {
            // remove the dockable from the side bar toolbar. docking is done by the restore step below
            root.setDockableShown(dockable);

            wrapper.setParent(null);
            wrapper.setHidden(false);

            if (hiddenToSide.contains(id)) {
                // a panel that was hidden with the close button goes back to its old place with the other panels
                showClosedDockable(dockable);
            }
            else {
                restoreAutoHiddenDockable(dockable, window);
            }

            DockingListeners.fireAutoShownEvent(dockable);
        }
    }

    // remove a dockable from its side bar toolbar without docking it
    private void removeFromSideBar(Dockable dockable) {
        Window window = DockingComponentUtils.findWindowForDockable(this, dockable);

        if (window == null) {
            return;
        }

        InternalRootDockingPanel root = internals.getRootPanels().get(window);

        if (root != null && root.isDockableHidden(dockable)) {
            root.setDockableShown(dockable);
            internals.getWrapper(dockable).setParent(null);
            internals.getWrapper(dockable).setHidden(false);
        }
    }

    // a detached panel goes back to its old place first. keep that place for the pin that follows
    private void attachFromFloatingWindow(Dockable dockable) {
        if (!isFloating(dockable)) {
            return;
        }

        AutoHideRestoreState state = detachRestoreStates.get(dockable.getPersistentID());

        attachDockable(dockable);

        if (state != null) {
            autoHideRestoreStates.put(dockable.getPersistentID(), state);
        }
    }

    /**
     * Remember where a dockable is docked before it is pinned to a side bar. The state is taken from the
     * window layout: the tab group (tabs and order), or the split side and divider size relative to a sibling.
     */
    private AutoHideRestoreState captureAutoHideState(Dockable dockable, Window window, ToolbarLocation location) {
        AutoHideRestoreState state = captureRestoreState(dockable, window);

        if (state != null) {
            state.toolbarLocation = location;
        }

        return state;
    }

    // remember the place of a dockable that is about to leave its window, so that it can be put back later
    public void captureDetachedState(Dockable dockable, Window window) {
        if (dockable == null || window == null || window instanceof FloatingFrame) {
            return;
        }

        AutoHideRestoreState state = captureRestoreState(dockable, window);

        if (state != null) {
            detachRestoreStates.put(dockable.getPersistentID(), state);
        }
    }

    private AutoHideRestoreState captureRestoreState(Dockable dockable, Window window) {
        try {
            AutoHideRestoreState state = new AutoHideRestoreState();
            state.restoreWindow = window;

            WindowLayout layout = dockingState.getWindowLayout(window);
            DockingLayoutNode rootNode = layout.getRootNode();
            DockingLayoutNode node = rootNode == null ? null : rootNode.findNode(dockable.getPersistentID());
            DockingLayoutNode parent = node == null ? null : node.getParent();

            if (parent instanceof DockingTabPanelNode) {
                DockingTabPanelNode tabNode = (DockingTabPanelNode) parent;
                List<DockingSimplePanelNode> tabs = tabNode.getPersistentIDs();

                if (tabs.size() > 1) {
                    for (int i = 0; i < tabs.size(); i++) {
                        String id = tabs.get(i).getPersistentID();
                        if (id.equals(dockable.getPersistentID())) {
                            state.kind = AutoHideRestoreState.Kind.TAB;
                            state.tabIndex = i;

                            state.candidates.clear();
                            for (DockingSimplePanelNode tab : tabs) {
                                if (!tab.getPersistentID().equals(dockable.getPersistentID())) {
                                    state.candidates.add(tab.getPersistentID());
                                }
                            }
                        }
                    }
                }
                else {
                    // a tab group with one dockable is placed in the window like a single panel
                    node = tabNode;
                    parent = tabNode.getParent();
                }
            }

            if (state.kind == null && parent instanceof DockingSplitPanelNode) {
                DockingSplitPanelNode split = (DockingSplitPanelNode) parent;
                boolean isLeft = split.getLeft() == node;
                boolean horizontal = split.getOrientation() == JSplitPane.HORIZONTAL_SPLIT;

                if (isLeft) {
                    state.region = horizontal ? DockingRegion.WEST : DockingRegion.NORTH;
                    state.dockDivider = split.getDividerProportion();
                }
                else {
                    state.region = horizontal ? DockingRegion.EAST : DockingRegion.SOUTH;
                    state.dockDivider = 1.0 - split.getDividerProportion();
                }

                collectDockableIDs(isLeft ? split.getRight() : split.getLeft(), state.candidates);
                state.kind = AutoHideRestoreState.Kind.SPLIT;

                // the split above this one is changed when the split collapses and grows back.
                // remember its size too, so the whole side bar keeps the same size
                DockingLayoutNode container = split.getParent();
                if (container instanceof DockingSplitPanelNode) {
                    state.containerDivider = ((DockingSplitPanelNode) container).getDividerProportion();
                }
            }

            // remember the current edge and size of the dockable to use as a fallback when the old neighbors are gone
            InternalRootDockingPanel root = internals.getRootPanels().get(window);

            if (root != null && root.getWidth() > 0 && root.getHeight() > 0) {
                Component component = internals.getWrapper(dockable).getDisplayPanel();

                if (component.getParent() != null) {
                    Rectangle bounds = SwingUtilities.convertRectangle(component.getParent(), component.getBounds(), root);

                    double centerX = bounds.x + bounds.width / 2.0;
                    double centerY = bounds.y + bounds.height / 2.0;
                    double westDistance = centerX;
                    double eastDistance = root.getWidth() - centerX;
                    double southDistance = root.getHeight() - centerY;

                    double proportion;

                    if (westDistance <= eastDistance && westDistance <= southDistance) {
                        state.fallbackRegion = DockingRegion.WEST;
                        proportion = (bounds.x + bounds.width) / (double) root.getWidth();
                    }
                    else if (eastDistance <= southDistance) {
                        state.fallbackRegion = DockingRegion.EAST;
                        proportion = (root.getWidth() - bounds.x) / (double) root.getWidth();
                    }
                    else {
                        state.fallbackRegion = DockingRegion.SOUTH;
                        proportion = (root.getHeight() - bounds.y) / (double) root.getHeight();
                    }

                    state.fallbackProportion = Math.max(0.05, Math.min(0.9, proportion));
                }
            }
            return state;
        }
        catch (RuntimeException e) {
            // if the layout cannot be read, fall back to the old default placement
            return null;
        }
    }

    private static void collectDockableIDs(DockingLayoutNode node, List<String> ids) {
        if (node == null) {
            return;
        }

        if (node instanceof DockingSimplePanelNode) {
            ids.add(((DockingSimplePanelNode) node).getPersistentID());
        }
        else if (node instanceof DockingTabPanelNode) {
            for (DockingSimplePanelNode tab : ((DockingTabPanelNode) node).getPersistentIDs()) {
                ids.add(tab.getPersistentID());
            }
        }
        else if (node instanceof DockingSplitPanelNode) {
            DockingSplitPanelNode split = (DockingSplitPanelNode) node;
            collectDockableIDs(split.getLeft(), ids);
            collectDockableIDs(split.getRight(), ids);
        }
    }

    // put an unpinned dockable back into its old tab group or split, with the old size
    private void restoreAutoHiddenDockable(Dockable dockable, Window window) {
        AutoHideRestoreState state = autoHideRestoreStates.remove(dockable.getPersistentID());

        restoreDockable(dockable, state, window);
    }

    // put a dockable back into its old tab group or split, with the old size
    private void restoreDockable(Dockable dockable, AutoHideRestoreState state, Window window) {
        boolean fromFloatingWindow = isFloating(dockable);

        Window targetWindow = window;

        if (targetWindow == null || !internals.getRootPanels().containsKey(targetWindow)) {
            targetWindow = mainWindow;
        }

        if (targetWindow == null || !internals.getRootPanels().containsKey(targetWindow)) {
            return;
        }

        if (state != null) {
            if (state.kind == AutoHideRestoreState.Kind.TAB || state.kind == AutoHideRestoreState.Kind.SPLIT) {
                Dockable target = findRestoreTarget(state.candidates, targetWindow);
                if (target != null) {
                    if (state.kind == AutoHideRestoreState.Kind.TAB) {
                        dock(dockable, target, DockingRegion.CENTER, 0.5);

                        DockableWrapper wrapper = internals.getWrapper(dockable);

                        if (wrapper.getParent() instanceof DockedTabbedPanel) {
                            ((DockedTabbedPanel) wrapper.getParent()).moveTab(dockable, state.tabIndex);
                        }
                    }
                    else {
                        dock(dockable, target, state.region, state.dockDivider);
                        restoreContainerDivider(dockable, state.containerDivider);
                    }

                    bringToFront(dockable);
                    return;
                }
            }

            DockingRegion region = state.fallbackRegion != null ? state.fallbackRegion : regionForToolbarLocation(state.toolbarLocation);
            double proportion = state.fallbackRegion != null ? state.fallbackProportion : 0.25;

            dock(dockable, targetWindow, region, proportion);

            if (fromFloatingWindow) {
                internals.getWrapper(dockable).setRoot(internals.getRootPanels().get(targetWindow));
            }
            return;
        }

        // no saved state, dock on the left edge like before
        if (fromFloatingWindow) {
            dock(dockable, targetWindow, DockingRegion.WEST, 0.25);
            internals.getWrapper(dockable).setRoot(internals.getRootPanels().get(targetWindow));
            return;
        }

        InternalRootDockingPanel root = internals.getRootPanels().get(targetWindow);

        if (root != null) {
            internals.getWrapper(dockable).setHidden(false);
            root.dock(dockable, DockingRegion.WEST, 0.25);
            internals.getWrapper(dockable).setWindow(targetWindow);
            internals.getWrapper(dockable).setRoot(root);
            DockingListeners.fireDockedEvent(dockable);
        }
    }

    // put the divider of the split around the restored split back to its saved size after the layout settles
    private void restoreContainerDivider(Dockable dockable, Double containerDivider) {
        if (containerDivider == null) {
            return;
        }

        DockableWrapper wrapper = internals.getWrapper(dockable);
        Component component = wrapper.getDisplayPanel();
        Component newSplit = SwingUtilities.getAncestorOfClass(DockedSplitPanel.class, component);

        if (!(newSplit instanceof DockedSplitPanel)) {
            return;
        }

        Component container = SwingUtilities.getAncestorOfClass(DockedSplitPanel.class, newSplit);

        if (container instanceof DockedSplitPanel) {
            SwingUtilities.invokeLater(() -> ((DockedSplitPanel) container).setDividerLocation(containerDivider));
        }
    }

    // find the first saved neighbor that is still visible in the window, so the dockable can attach to it again
    private Dockable findRestoreTarget(List<String> candidateIDs, Window window) {
        Dockable otherWindowTarget = null;

        for (String id : candidateIDs) {
            if (!internals.hasDockable(id)) {
                continue;
            }

            Dockable candidate = internals.getDockable(id);

            if (isAutoHidden(candidate) || !isDocked(candidate)) {
                continue;
            }

            DockableWrapper wrapper = internals.getWrapper(candidate);
            Window candidateWindow = wrapper.getWindow();

            if (wrapper.getParent() == null || candidateWindow == null || !internals.getRootPanels().containsKey(candidateWindow)) {
                continue;
            }

            if (candidateWindow == window) {
                return candidate;
            }

            if (otherWindowTarget == null) {
                otherWindowTarget = candidate;
            }
        }

        return otherWindowTarget;
    }

    private static DockingRegion regionForToolbarLocation(ToolbarLocation location) {
        if (location == ToolbarLocation.EAST) {
            return DockingRegion.EAST;
        }
        if (location == ToolbarLocation.SOUTH) {
            return DockingRegion.SOUTH;
        }
        return DockingRegion.WEST;
    }

    // saved placement of a panel that is pinned to a side bar
    private static class AutoHideRestoreState {
        enum Kind { TAB, SPLIT }

        Kind kind;
        final List<String> candidates = new ArrayList<>();
        int tabIndex = -1;
        DockingRegion region;
        double dockDivider = 0.5;
        ToolbarLocation toolbarLocation;
        Window restoreWindow;
        DockingRegion fallbackRegion;
        double fallbackProportion = 0.25;
        Double containerDivider;
    }

    public void autoShowDockable(String persistentID) {
        autoShowDockable(internals.getDockable(persistentID));
    }

    // true when the dockable is pinned to a side bar toolbar
    public boolean isAutoHidden(Dockable dockable) {
        Window window = DockingComponentUtils.findWindowForDockable(this, dockable);
        InternalRootDockingPanel root = window == null ? null : internals.getRootPanels().get(window);

        return root != null && root.isDockableHidden(dockable);
    }

    public boolean isAutoHidden(String persistentID) {
        return isAutoHidden(internals.getDockable(persistentID));
    }

    public void autoHideDockable(Dockable dockable) {
        if (isAutoHidden(dockable)) {
            return;
        }

        pendingAutoHides.remove(dockable.getPersistentID());

        // a detached panel must first go back into the docking window, then it can be pinned
        attachFromFloatingWindow(dockable);

        Window window = DockingComponentUtils.findWindowForDockable(this, dockable);
        InternalRootDockingPanel root = DockingComponentUtils.rootForWindow(this, window);

        Component component = (Component) dockable;

        Point posInFrame = component.getLocation();
        SwingUtilities.convertPointToScreen(posInFrame, component.getParent());
        SwingUtilities.convertPointFromScreen(posInFrame, root);

        posInFrame.x += component.getWidth() / 2;
        posInFrame.y += component.getHeight() / 2;

        DockableStyle autoHideStyle = dockable.getAutoHideStyle();
        RootDockingPanelAPI rootPanel = root.getRootPanel();

        // location availability
        Map<ToolbarLocation, Boolean> sideMap = Map.of(
                ToolbarLocation.WEST, rootPanel.isLocationSupported(ToolbarLocation.WEST),
                ToolbarLocation.EAST, rootPanel.isLocationSupported(ToolbarLocation.EAST),
                ToolbarLocation.SOUTH, rootPanel.isLocationSupported(ToolbarLocation.SOUTH) &&
                        (autoHideStyle == DockableStyle.BOTH || autoHideStyle == DockableStyle.HORIZONTAL)
        );

        // distances from each side
        Map<ToolbarLocation, Integer> distanceMap = Map.of(
                ToolbarLocation.WEST, posInFrame.x,
                ToolbarLocation.EAST, window.getWidth() - posInFrame.x,
                ToolbarLocation.SOUTH, window.getHeight() - posInFrame.y
        );

        var minSideOpt = distanceMap.entrySet()
                .stream()
                .filter(e -> sideMap.get(e.getKey()))  // keep the supported ones
                .min(Map.Entry.comparingByValue()); // choose the shortest distance

        if (minSideOpt.isPresent()) {
            ToolbarLocation location = minSideOpt.get().getKey();
            autoHideDockable(dockable, location);
        }
    }

    public void autoHideDockable(String persistentID) {
        autoHideDockable(internals.getDockable(persistentID));
    }

    public void autoHideDockable(Dockable dockable, ToolbarLocation location) {
        // a detached panel must first go back into the docking window, then it can be pinned
        attachFromFloatingWindow(dockable);

        Window window = DockingComponentUtils.findWindowForDockable(this, dockable);

        autoHideDockable(dockable, location, window);
    }

    public void autoHideDockable(String persistentID, ToolbarLocation location) {
        autoHideDockable(internals.getDockable(persistentID), location);
    }

    public void autoHideDockable(Dockable dockable, ToolbarLocation location, Window window) {
        pendingAutoHides.remove(dockable.getPersistentID());

        InternalRootDockingPanel root = internals.getRootPanels().get(window);

        RootDockingPanelAPI root1 = root.getRootPanel();
        if (isAutoHidden(dockable)) {
            return;
        }

        InternalRootDockingPanel internalRoot = internals.getRootPanels().get(window);

        Component component = (Component) dockable;

        Point posInFrame = component.getLocation();
        SwingUtilities.convertPointToScreen(posInFrame, component.getParent());
        SwingUtilities.convertPointFromScreen(posInFrame, internalRoot);

        posInFrame.x += component.getWidth() / 2;
        posInFrame.y += component.getHeight() / 2;

        if (!root1.isAutoHideSupported()) {
            return;
        }

        // remember where the dockable was docked (tab group, split position and size) before hiding it
        if (!autoHideRestoreStates.containsKey(dockable.getPersistentID())) {
            AutoHideRestoreState restoreState = captureAutoHideState(dockable, window, location);
            if (restoreState != null) {
                autoHideRestoreStates.put(dockable.getPersistentID(), restoreState);
            }
        }

        boolean floating = Floating.isFloating();
        try {
            // pretend we're floating this dockable to prevent the frame from closing
            Floating.setFloating(true);
            undock(dockable);
        }
        finally {
            Floating.setFloating(floating);
        }

        // reset the window, undocking the dockable sets it to null
        DockableWrapper wrapper = internals.getWrapper(dockable);

        wrapper.setWindow(window);
        wrapper.setRoot(root);
        wrapper.setHidden(true);

        internalRoot.setDockableHidden(wrapper, location);

        DockingListeners.fireAutoHiddenEvent(dockable);
        DockingListeners.fireHiddenEvent(dockable);
    }

    public void autoHideDockable(String persistentID, ToolbarLocation location, Window window) {
        autoHideDockable(internals.getDockable(persistentID), location, window);
    }

    public void hideAllAutoHidePanels() {
        for (InternalRootDockingPanel rootPanel : internals.getRootPanels().values()) {
            rootPanel.hideHiddenPanels();
        }
    }

    public void hideAutoHidePanel(Dockable dockable) {
        if (dockable == null) {
            return;
        }
        Window window = DockingComponentUtils.findWindowForDockable(this, dockable);
        InternalRootDockingPanel root = window == null ? null : internals.getRootPanels().get(window);
        if (root != null) {
            root.hideDockablePanel(dockable);
        }
    }

    public void showAutoHidePanel(Dockable dockable) {
        if (dockable == null) {
            return;
        }
        Window window = DockingComponentUtils.findWindowForDockable(this, dockable);
        InternalRootDockingPanel root = window == null ? null : internals.getRootPanels().get(window);
        if (root != null) {
            root.showDockablePanel(dockable);
        }
    }

    public boolean isAutoHidePanelDisplayed(Dockable dockable) {
        if (dockable == null) {
            return false;
        }
        Window window = DockingComponentUtils.findWindowForDockable(this, dockable);
        InternalRootDockingPanel root = window == null ? null : internals.getRootPanels().get(window);
        return root != null && root.isDockablePanelDisplayed(dockable);
    }

    /**
     * display a dockable
     *
     * @param persistentID The persistentID of the dockable to display
     */
    public void display(String persistentID) {
        display(internals.getDockable(persistentID));
    }

    /**
     * Display a dockable
     * <p>
     * if the dockable is already docked, then bringToFront is called.
     * if it is not docked, then dock is called, docking it with dockables of the same type
     *
     * @param dockable The dockable to display
     */
    public void display(Dockable dockable) {
        if (dockable == null) {
            return;
        }

        if (isAutoHidden(dockable)) {
            autoShowDockable(dockable);
            return;
        }

        pendingAutoHides.remove(dockable.getPersistentID());

        if (isDocked(dockable)) {
            bringToFront(dockable);
            return;
        }

        String id = dockable.getPersistentID();

        // a closed panel goes back to its old place
        if (closedPanels.contains(id) || hiddenByClose.contains(id)) {
            showClosedDockable(dockable);
            return;
        }

        // a panel that was detached or undocked goes back to its saved place
        AutoHideRestoreState state = detachRestoreStates.get(id);

        if (state != null) {
            detachRestoreStates.remove(id);
            restoreDockable(dockable, state, state.restoreWindow);
            return;
        }

        // go through all the dockables and find the first one that is the same type
        Optional<Dockable> firstOfType = DockingComponentUtils.findFirstDockableOfType(this, dockable.getType());

        if (firstOfType.isPresent()) {
            dock(dockable, firstOfType.get(), DockingRegion.CENTER);
        }
        else {
            // if we didn't find any dockables of the same type, we'll dock to north
            // TODO this is a bit boring. we should have a better way to do this
            dock(dockable, mainWindow, DockingRegion.NORTH);
        }
    }

    /**
     * update the tab text on a dockable if it is in a tabbed panel
     *
     * @param persistentID The persistentID of the dockable to update
     */
    public void updateTabInfo(String persistentID) {
        updateTabInfo(internals.getDockable(persistentID));
    }

    /**
     * update the tab text on a dockable if it is in a tabbed panel
     *
     * @param dockable The dockable to update
     */
    public void updateTabInfo(Dockable dockable) {
        if (!isDocked(dockable)) {
            // if the dockable isn't docked then we don't have to do anything to update its tab text
            return;
        }

        DockableWrapper wrapper = internals.getWrapper(dockable);

        wrapper.getHeaderUI().update();

        DockingPanel parent = wrapper.getParent();

        if (parent instanceof DockedTabbedPanel) {
            ((DockedTabbedPanel) parent).updateTabInfo(dockable);
        }
    }

    /**
     * Add a new maximize listener. Will be called when a dockable is maximized
     *
     * @param listener Listener to add
     */
    public void addMaximizeListener(MaximizeListener listener) {
        DockingListeners.addMaximizeListener(listener);
    }

    /**
     * Remove a previously added maximize listener. No-op if the listener isn't in the list
     *
     * @param listener Listener to remove
     */
    public void removeMaximizeListener(MaximizeListener listener) {
        DockingListeners.removeMaximizeListener(listener);
    }

    /**
     * Add a new docking listener
     *
     * @param listener Listener to add
     */
    public void addDockingListener(DockingListener listener) {
        DockingListeners.addDockingListener(listener);
    }

    /**
     * Remove a docking listener
     *
     * @param listener Listener to remove
     */
    public void removeDockingListener(DockingListener listener) {
        DockingListeners.removeDockingListener(listener);
    }

    /**
     * Add a new floating frame listener
     *
     * @param listener Listener to add
     */
    public void addNewFloatingFrameListener(NewFloatingFrameListener listener) {
        DockingListeners.addNewFloatingFrameListener(listener);
    }

    /**
     * Remove a floating frame listener
     *
     * @param listener Listener to remove
     */
    public void removeNewFloatingFrameListener(NewFloatingFrameListener listener) {
        DockingListeners.removeNewFloatingFrameListener(listener);
    }

    /**
     * Set the listener used to create dynamic dockables
     *
     * @param listener User defined listener
     */
    public void setUserDynamicDockableCreationListener(DynamicDockableCreationListener listener) {
        dockingState.setUserDynamicDockableCreationListener(listener);
    }
}
